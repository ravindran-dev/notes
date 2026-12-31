// SPDX-License-Identifier: MIT
#pragma once

#include <QHash>
#include <QJsonObject>
#include <QObject>
#include <QTcpServer>
#include <QTcpSocket>
#include <QTimer>
#include <QUdpSocket>

class NoteStore;

class SyncServer : public QObject
{
    Q_OBJECT
public:
    explicit SyncServer(NoteStore *store, QObject *parent = nullptr);
    ~SyncServer() override;

    bool start(int port);
    void stop();
    bool isListening() const;

    static constexpr quint16 DiscoveryPort = 47822;

private slots:
    void onNewConnection();
    void onReadyRead(QTcpSocket *socket);
    void onDiscoveryRead();
    void sendHeartbeat();
    void broadcastPresence();

private:
    struct Peer {
        QByteArray buffer;
        enum Mode { Unknown, Http, Duplex } mode = Unknown;
        bool authenticated = false;
        QString deviceId;
        QString deviceName;
        qint64 lastSeenMs = 0;
    };

    void handleHttp(QTcpSocket *socket, Peer &peer);
    void handleDuplex(QTcpSocket *socket, Peer &peer);
    void processDuplexMessage(QTcpSocket *socket, Peer &peer, const QJsonObject &msg);
    void sendDuplex(QTcpSocket *socket, const QJsonObject &msg);
    void broadcastDuplex(const QJsonObject &msg, QTcpSocket *except = nullptr);
    void sendHttpJson(QTcpSocket *socket, int statusCode, const QByteArray &statusText, const QByteArray &body);
    void updatePeerList();
    bool checkPin(const QHash<QString, QString> &headers) const;
    void writeSyncStatusFile() const;

    NoteStore *m_store;
    QTcpServer m_server;
    QUdpSocket m_udp;
    QTimer m_heartbeatTimer;
    QTimer m_beaconTimer;
    QHash<QTcpSocket *, Peer> m_peers;
    int m_port = 47821;
};
