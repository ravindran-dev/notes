// SPDX-License-Identifier: MIT
#include "core/syncserver.h"
#include "core/notestore.h"

#include <QDateTime>
#include <QDir>
#include <QFileInfo>
#include <QHostAddress>
#include <QJsonArray>
#include <QJsonDocument>
#include <QSaveFile>
#include <QUuid>

SyncServer::SyncServer(NoteStore *store, QObject *parent)
    : QObject(parent)
    , m_store(store)
{
    connect(&m_server, &QTcpServer::newConnection, this, &SyncServer::onNewConnection);
    connect(&m_udp, &QUdpSocket::readyRead, this, &SyncServer::onDiscoveryRead);

    m_heartbeatTimer.setInterval(15000);
    connect(&m_heartbeatTimer, &QTimer::timeout, this, &SyncServer::sendHeartbeat);

    m_beaconTimer.setInterval(4000);
    connect(&m_beaconTimer, &QTimer::timeout, this, &SyncServer::broadcastPresence);

    // Push local mutations immediately to every connected full-duplex peer!
    connect(m_store, &NoteStore::localNoteUpserted, this, [this](const QJsonObject &note) {
        QJsonObject msg;
        msg.insert(QStringLiteral("type"), QStringLiteral("patch"));
        msg.insert(QStringLiteral("msgId"), QUuid::createUuid().toString(QUuid::WithoutBraces));
        msg.insert(QStringLiteral("note"), note);
        broadcastDuplex(msg);
    });
    connect(m_store, &NoteStore::localNoteDeleted, this, [this](const QString &id, qint64 deletedAt, const QString &deletedBy, qint64 rev) {
        QJsonObject msg;
        msg.insert(QStringLiteral("type"), QStringLiteral("delete"));
        msg.insert(QStringLiteral("msgId"), QUuid::createUuid().toString(QUuid::WithoutBraces));
        msg.insert(QStringLiteral("id"), id);
        msg.insert(QStringLiteral("deletedAt"), deletedAt);
        msg.insert(QStringLiteral("deletedBy"), deletedBy);
        msg.insert(QStringLiteral("deletedRev"), rev);
        broadcastDuplex(msg);
    });
    connect(m_store, &NoteStore::localHeadingsChanged, this, [this](const QStringList &headings) {
        QJsonObject msg;
        msg.insert(QStringLiteral("type"), QStringLiteral("headings"));
        msg.insert(QStringLiteral("msgId"), QUuid::createUuid().toString(QUuid::WithoutBraces));
        msg.insert(QStringLiteral("headings"), QJsonArray::fromStringList(headings));
        broadcastDuplex(msg);
    });
    connect(m_store, &NoteStore::fullResyncRequested, this, [this] {
        QJsonObject msg;
        msg.insert(QStringLiteral("type"), QStringLiteral("snapshot"));
        msg.insert(QStringLiteral("msgId"), QUuid::createUuid().toString(QUuid::WithoutBraces));
        msg.insert(QStringLiteral("data"), m_store->toJsonObject());
        broadcastDuplex(msg);
    });
    // Push live Dmon desktop theme changes immediately to connected phones!
    connect(m_store, &NoteStore::themeChanged, this, [this] {
        QJsonObject msg;
        msg.insert(QStringLiteral("type"), QStringLiteral("theme"));
        msg.insert(QStringLiteral("theme"), QJsonObject::fromVariantMap(m_store->theme()));
        broadcastDuplex(msg);
    });
}

SyncServer::~SyncServer()
{
    stop();
}

bool SyncServer::start(int port)
{
    stop();
    m_port = port;
    const bool ok = m_server.listen(QHostAddress::AnyIPv4, static_cast<quint16>(port));
    if (ok) {
        m_udp.bind(QHostAddress::AnyIPv4, DiscoveryPort, QUdpSocket::ShareAddress | QUdpSocket::ReuseAddressHint);
        m_heartbeatTimer.start();
        m_beaconTimer.start();
        broadcastPresence();
        m_store->setSyncStatus(QStringLiteral("Ready on port %1").arg(port));
    } else {
        m_store->setSyncStatus(QStringLiteral("Error: %1").arg(m_server.errorString()));
    }
    writeSyncStatusFile();
    return ok;
}

void SyncServer::stop()
{
    m_heartbeatTimer.stop();
    m_beaconTimer.stop();
    m_udp.close();
    if (m_server.isListening()) {
        m_server.close();
    }
    const auto sockets = m_peers.keys();
    m_peers.clear();
    for (QTcpSocket *s : sockets) {
        s->disconnectFromHost();
        s->deleteLater();
    }
    m_store->setConnectedPeers({});
    m_store->setSyncStatus(QStringLiteral("Off"));
    writeSyncStatusFile();
}

bool SyncServer::isListening() const { return m_server.isListening(); }

void SyncServer::onNewConnection()
{
    while (QTcpSocket *socket = m_server.nextPendingConnection()) {
        Peer peer;
        peer.lastSeenMs = QDateTime::currentMSecsSinceEpoch();
        m_peers.insert(socket, peer);
        socket->setSocketOption(QAbstractSocket::LowDelayOption, 1);
        socket->setSocketOption(QAbstractSocket::KeepAliveOption, 1);
        connect(socket, &QTcpSocket::readyRead, this, [this, socket] { onReadyRead(socket); });
        connect(socket, &QTcpSocket::disconnected, this, [this, socket] {
            const bool wasAuth = m_peers.value(socket).authenticated;
            const QString name = m_peers.value(socket).deviceName;
            m_peers.remove(socket);
            socket->deleteLater();
            if (wasAuth) {
                updatePeerList();
                m_store->toastRequested(QStringLiteral("%1 disconnected").arg(name.isEmpty() ? QStringLiteral("Phone") : name), false);
            }
        });
    }
}

void SyncServer::onReadyRead(QTcpSocket *socket)
{
    if (!m_peers.contains(socket)) {
        return;
    }
    Peer &peer = m_peers[socket];
    peer.buffer += socket->readAll();
    peer.lastSeenMs = QDateTime::currentMSecsSinceEpoch();
    if (peer.buffer.size() > 16 * 1024 * 1024) {
        socket->disconnectFromHost();
        return;
    }
    if (peer.mode == Peer::Unknown && !peer.buffer.isEmpty()) {
        const char first = peer.buffer.trimmed().isEmpty() ? '\0' : peer.buffer.trimmed().at(0);
        if (first == '{') {
            peer.mode = Peer::Duplex;
        } else if (first != '\0') {
            peer.mode = Peer::Http;
        }
    }
    if (peer.mode == Peer::Duplex) {
        handleDuplex(socket, peer);
    } else if (peer.mode == Peer::Http) {
        handleHttp(socket, peer);
    }
}

void SyncServer::handleDuplex(QTcpSocket *socket, Peer &peer)
{
    while (true) {
        const int nl = peer.buffer.indexOf('\n');
        if (nl < 0) {
            break;
        }
        const QByteArray line = peer.buffer.left(nl).trimmed();
        peer.buffer.remove(0, nl + 1);
        if (line.isEmpty()) {
            continue;
        }
        const QJsonDocument doc = QJsonDocument::fromJson(line);
        if (!doc.isObject()) {
            QJsonObject err;
            err.insert(QStringLiteral("type"), QStringLiteral("error"));
            err.insert(QStringLiteral("message"), QStringLiteral("Invalid JSON frame"));
            sendDuplex(socket, err);
            continue;
        }
        processDuplexMessage(socket, peer, doc.object());
    }
}

void SyncServer::processDuplexMessage(QTcpSocket *socket, Peer &peer, const QJsonObject &msg)
{
    const QString type = msg.value(QStringLiteral("type")).toString();
    const QString msgId = msg.value(QStringLiteral("msgId")).toString();

    if (type == QStringLiteral("hello")) {
        const QString pin = msg.value(QStringLiteral("pin")).toString().trimmed();
        if (pin.isEmpty() || pin != m_store->syncPin()) {
            QJsonObject err;
            err.insert(QStringLiteral("type"), QStringLiteral("error"));
            err.insert(QStringLiteral("code"), QStringLiteral("auth"));
            err.insert(QStringLiteral("message"), QStringLiteral("Invalid pairing PIN"));
            sendDuplex(socket, err);
            socket->disconnectFromHost();
            return;
        }
        peer.authenticated = true;
        peer.deviceId = msg.value(QStringLiteral("deviceId")).toString();
        peer.deviceName = msg.value(QStringLiteral("deviceName")).toString(QStringLiteral("Android Phone"));

        QJsonObject welcome;
        welcome.insert(QStringLiteral("type"), QStringLiteral("welcome"));
        welcome.insert(QStringLiteral("protocol"), 2);
        welcome.insert(QStringLiteral("deviceId"), m_store->deviceId());
        welcome.insert(QStringLiteral("deviceName"), m_store->deviceName());
        welcome.insert(QStringLiteral("snapshot"), m_store->toJsonObject());
        welcome.insert(QStringLiteral("theme"), QJsonObject::fromVariantMap(m_store->theme()));
        sendDuplex(socket, welcome);

        // If client sent its initial snapshot right in hello, merge & push back deltas immediately!
        if (msg.contains(QStringLiteral("snapshot")) && msg.value(QStringLiteral("snapshot")).isObject()) {
            m_store->mergePayload(msg.value(QStringLiteral("snapshot")).toObject(), false);
            QJsonObject afterMerge;
            afterMerge.insert(QStringLiteral("type"), QStringLiteral("snapshot"));
            afterMerge.insert(QStringLiteral("msgId"), QUuid::createUuid().toString(QUuid::WithoutBraces));
            afterMerge.insert(QStringLiteral("data"), m_store->toJsonObject());
            broadcastDuplex(afterMerge);
        }

        updatePeerList();
        emit m_store->toastRequested(QStringLiteral("Live sync connected: %1").arg(peer.deviceName), false);
        return;
    }

    if (type == QStringLiteral("ping")) {
        QJsonObject pong;
        pong.insert(QStringLiteral("type"), QStringLiteral("pong"));
        sendDuplex(socket, pong);
        return;
    }
    if (type == QStringLiteral("pong") || type == QStringLiteral("ack")) {
        return;
    }

    if (!peer.authenticated) {
        QJsonObject err;
        err.insert(QStringLiteral("type"), QStringLiteral("error"));
        err.insert(QStringLiteral("code"), QStringLiteral("auth"));
        err.insert(QStringLiteral("message"), QStringLiteral("Not authenticated"));
        sendDuplex(socket, err);
        socket->disconnectFromHost();
        return;
    }

    if (type == QStringLiteral("snapshot") && msg.value(QStringLiteral("data")).isObject()) {
        const QVariantMap stats = m_store->mergePayload(msg.value(QStringLiteral("data")).toObject(), false);
        if (!msgId.isEmpty()) {
            QJsonObject ack;
            ack.insert(QStringLiteral("type"), QStringLiteral("ack"));
            ack.insert(QStringLiteral("msgId"), msgId);
            ack.insert(QStringLiteral("stats"), QJsonObject::fromVariantMap(stats));
            sendDuplex(socket, ack);
        }
        // Broadcast merged truth to every connected peer so phone & laptop converge identically
        QJsonObject merged;
        merged.insert(QStringLiteral("type"), QStringLiteral("snapshot"));
        merged.insert(QStringLiteral("msgId"), QUuid::createUuid().toString(QUuid::WithoutBraces));
        merged.insert(QStringLiteral("data"), m_store->toJsonObject());
        if (stats.value(QStringLiteral("added")).toInt() > 0
            || stats.value(QStringLiteral("updated")).toInt() > 0
            || stats.value(QStringLiteral("deleted")).toInt() > 0) {
            broadcastDuplex(merged);
        } else {
            // Still send back to caller so caller knows it has latest
            sendDuplex(socket, merged);
        }
        return;
    }

    if (type == QStringLiteral("patch") && msg.value(QStringLiteral("note")).isObject()) {
        const QVariantMap result = m_store->mergeSingleNote(msg.value(QStringLiteral("note")).toObject(), true);
        if (!msgId.isEmpty()) {
            QJsonObject ack;
            ack.insert(QStringLiteral("type"), QStringLiteral("ack"));
            ack.insert(QStringLiteral("msgId"), msgId);
            sendDuplex(socket, ack);
        }
        // If merge produced a conflict copy or combined checklist, echo merged version to all peers
        if (!result.isEmpty()) {
            QJsonObject syncMsg;
            syncMsg.insert(QStringLiteral("type"), QStringLiteral("patch"));
            syncMsg.insert(QStringLiteral("msgId"), QUuid::createUuid().toString(QUuid::WithoutBraces));
            syncMsg.insert(QStringLiteral("note"), QJsonObject::fromVariantMap(result));
            broadcastDuplex(syncMsg, result.value(QStringLiteral("conflicts")).toList().isEmpty() ? socket : nullptr);
        }
        return;
    }

    if (type == QStringLiteral("delete")) {
        const QString id = msg.value(QStringLiteral("id")).toString();
        const qint64 deletedAt = msg.value(QStringLiteral("deletedAt")).toVariant().toLongLong();
        const QString deletedBy = msg.value(QStringLiteral("deletedBy")).toString(peer.deviceId);
        const qint64 deletedRev = msg.value(QStringLiteral("deletedRev")).toVariant().toLongLong();
        m_store->applyRemoteDelete(id, deletedAt, deletedBy, deletedRev);
        if (!msgId.isEmpty()) {
            QJsonObject ack;
            ack.insert(QStringLiteral("type"), QStringLiteral("ack"));
            ack.insert(QStringLiteral("msgId"), msgId);
            sendDuplex(socket, ack);
        }
        broadcastDuplex(msg, socket);
        return;
    }

    if (type == QStringLiteral("headings")) {
        for (const QJsonValue &v : msg.value(QStringLiteral("headings")).toArray()) {
            m_store->addHeading(v.toString());
        }
        if (!msgId.isEmpty()) {
            QJsonObject ack;
            ack.insert(QStringLiteral("type"), QStringLiteral("ack"));
            ack.insert(QStringLiteral("msgId"), msgId);
            sendDuplex(socket, ack);
        }
        broadcastDuplex(msg, socket);
        return;
    }
}

void SyncServer::sendDuplex(QTcpSocket *socket, const QJsonObject &msg)
{
    if (socket && socket->state() == QAbstractSocket::ConnectedState) {
        socket->write(QJsonDocument(msg).toJson(QJsonDocument::Compact) + '\n');
        socket->flush();
    }
}

void SyncServer::broadcastDuplex(const QJsonObject &msg, QTcpSocket *except)
{
    const QByteArray frame = QJsonDocument(msg).toJson(QJsonDocument::Compact) + '\n';
    for (auto it = m_peers.begin(); it != m_peers.end(); ++it) {
        if (it.key() != except && it.value().mode == Peer::Duplex && it.value().authenticated) {
            it.key()->write(frame);
            it.key()->flush();
        }
    }
}

void SyncServer::sendHeartbeat()
{
    const qint64 now = QDateTime::currentMSecsSinceEpoch();
    QJsonObject ping;
    ping.insert(QStringLiteral("type"), QStringLiteral("ping"));
    QList<QTcpSocket *> stale;
    for (auto it = m_peers.begin(); it != m_peers.end(); ++it) {
        if (it.value().mode == Peer::Duplex && it.value().authenticated) {
            if (now - it.value().lastSeenMs > 45000) {
                stale.append(it.key());
            } else {
                sendDuplex(it.key(), ping);
            }
        }
    }
    for (QTcpSocket *s : stale) {
        s->disconnectFromHost();
    }
}

void SyncServer::onDiscoveryRead()
{
    while (m_udp.hasPendingDatagrams()) {
        QByteArray data;
        data.resize(static_cast<int>(m_udp.pendingDatagramSize()));
        QHostAddress sender;
        quint16 senderPort = 0;
        m_udp.readDatagram(data.data(), data.size(), &sender, &senderPort);
        if (data.contains("DMON_NOTES_DISCOVER")) {
            QJsonObject reply;
            reply.insert(QStringLiteral("app"), QStringLiteral("dmon-notes"));
            reply.insert(QStringLiteral("protocol"), 2);
            reply.insert(QStringLiteral("port"), m_port);
            reply.insert(QStringLiteral("deviceId"), m_store->deviceId());
            reply.insert(QStringLiteral("deviceName"), m_store->deviceName());
            m_udp.writeDatagram(QJsonDocument(reply).toJson(QJsonDocument::Compact), sender, senderPort);
        }
    }
}

void SyncServer::broadcastPresence()
{
    if (!m_server.isListening()) {
        return;
    }
    QJsonObject beacon;
    beacon.insert(QStringLiteral("app"), QStringLiteral("dmon-notes"));
    beacon.insert(QStringLiteral("protocol"), 2);
    beacon.insert(QStringLiteral("port"), m_port);
    beacon.insert(QStringLiteral("deviceId"), m_store->deviceId());
    beacon.insert(QStringLiteral("deviceName"), m_store->deviceName());
    const QByteArray payload = QJsonDocument(beacon).toJson(QJsonDocument::Compact);
    m_udp.writeDatagram(payload, QHostAddress::Broadcast, DiscoveryPort);
}

void SyncServer::updatePeerList()
{
    QVariantList list;
    QStringList names;
    for (auto it = m_peers.begin(); it != m_peers.end(); ++it) {
        if (it.value().authenticated) {
            QVariantMap p;
            p.insert(QStringLiteral("deviceId"), it.value().deviceId);
            p.insert(QStringLiteral("deviceName"), it.value().deviceName);
            p.insert(QStringLiteral("address"), it.key()->peerAddress().toString());
            list.append(p);
            names.append(it.value().deviceName);
        }
    }
    m_store->setConnectedPeers(list);
    if (names.isEmpty()) {
        m_store->setSyncStatus(m_server.isListening()
                                   ? QStringLiteral("Ready on port %1").arg(m_port)
                                   : QStringLiteral("Off"));
    } else {
        m_store->setSyncStatus(QStringLiteral("Live · %1").arg(names.join(QStringLiteral(", "))));
    }
    writeSyncStatusFile();
}

void SyncServer::writeSyncStatusFile() const
{
    const QString path = QFileInfo(m_store->dataPath()).dir().filePath(QStringLiteral("sync-status.json"));
    QDir().mkpath(QFileInfo(path).absolutePath());
    QJsonObject obj;
    obj.insert(QStringLiteral("listening"), m_server.isListening());
    obj.insert(QStringLiteral("port"), m_port);
    obj.insert(QStringLiteral("duplex"), m_store->duplexConnected());
    obj.insert(QStringLiteral("status"), m_store->syncStatus());
    obj.insert(QStringLiteral("updatedAt"), QDateTime::currentMSecsSinceEpoch());
    QSaveFile f(path);
    if (f.open(QIODevice::WriteOnly | QIODevice::Truncate)) {
        f.write(QJsonDocument(obj).toJson(QJsonDocument::Compact));
        f.commit();
    }
}

bool SyncServer::checkPin(const QHash<QString, QString> &headers) const
{
    const QString provided = headers.value(QStringLiteral("x-dmon-pin")).trimmed();
    return !provided.isEmpty() && provided == m_store->syncPin();
}

void SyncServer::sendHttpJson(QTcpSocket *socket, int statusCode, const QByteArray &statusText, const QByteArray &body)
{
    QByteArray response;
    response += "HTTP/1.1 " + QByteArray::number(statusCode) + " " + statusText + "\r\n";
    response += "Content-Type: application/json; charset=utf-8\r\n";
    response += "Content-Length: " + QByteArray::number(body.size()) + "\r\n";
    response += "Connection: close\r\n\r\n";
    response += body;
    socket->write(response);
    socket->disconnectFromHost();
}

void SyncServer::handleHttp(QTcpSocket *socket, Peer &peer)
{
    const int headerEnd = peer.buffer.indexOf("\r\n\r\n");
    if (headerEnd < 0) {
        return;
    }
    const QList<QByteArray> lines = peer.buffer.left(headerEnd).split('\n');
    if (lines.isEmpty()) {
        sendHttpJson(socket, 400, "Bad Request", R"({"error":"Malformed request"})");
        return;
    }
    const QList<QByteArray> req = lines.first().trimmed().split(' ');
    if (req.size() < 2) {
        sendHttpJson(socket, 400, "Bad Request", R"({"error":"Malformed request line"})");
        return;
    }
    const QByteArray method = req.at(0);
    const QByteArray path = req.at(1);

    QHash<QString, QString> headers;
    int contentLength = 0;
    for (int i = 1; i < lines.size(); ++i) {
        const QByteArray line = lines.at(i).trimmed();
        const int colon = line.indexOf(':');
        if (colon > 0) {
            const QString key = QString::fromLatin1(line.left(colon).trimmed()).toLower();
            const QString val = QString::fromUtf8(line.mid(colon + 1).trimmed());
            headers.insert(key, val);
            if (key == QStringLiteral("content-length")) {
                contentLength = val.toInt();
            }
        }
    }
    const QByteArray body = peer.buffer.mid(headerEnd + 4);
    if (body.size() < contentLength) {
        return;
    }

    if (path == "/api/ping" && method == "GET") {
        QJsonObject pong;
        pong.insert(QStringLiteral("app"), QStringLiteral("dmon-notes"));
        pong.insert(QStringLiteral("protocol"), 2);
        pong.insert(QStringLiteral("duplex"), true);
        pong.insert(QStringLiteral("deviceId"), m_store->deviceId());
        pong.insert(QStringLiteral("deviceName"), m_store->deviceName());
        pong.insert(QStringLiteral("pinRequired"), true);
        sendHttpJson(socket, 200, "OK", QJsonDocument(pong).toJson(QJsonDocument::Compact));
        return;
    }

    if (!checkPin(headers)) {
        sendHttpJson(socket, 401, "Unauthorized", R"({"error":"Invalid or missing PIN"})");
        return;
    }

    if (path == "/api/notes" && method == "GET") {
        sendHttpJson(socket, 200, "OK", QJsonDocument(m_store->toJsonObject()).toJson(QJsonDocument::Compact));
        return;
    }

    if (path == "/api/sync" && method == "POST") {
        const QJsonDocument doc = QJsonDocument::fromJson(body);
        if (!doc.isObject()) {
            sendHttpJson(socket, 400, "Bad Request", R"({"error":"Expected JSON object"})");
            return;
        }
        const QVariantMap stats = m_store->mergePayload(doc.object(), true);
        QJsonObject response = m_store->toJsonObject();
        response.insert(QStringLiteral("syncStats"), QJsonObject::fromVariantMap(stats));
        sendHttpJson(socket, 200, "OK", QJsonDocument(response).toJson(QJsonDocument::Compact));
        return;
    }

    sendHttpJson(socket, 404, "Not Found", R"({"error":"Not found"})");
}
