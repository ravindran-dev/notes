// SPDX-License-Identifier: MIT
#include "core/notestore.h"

#include <QClipboard>
#include <QCryptographicHash>
#include <QDate>
#include <QDateTime>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QGuiApplication>
#include <QHostAddress>
#include <QHostInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QNetworkInterface>
#include <QRandomGenerator>
#include <QSaveFile>
#include <QStandardPaths>
#include <QUrl>
#include <QUuid>

#include <algorithm>

NoteStore::NoteStore(const QString &customDataPath, QObject *parent)
    : QObject(parent)
{
    if (!customDataPath.isEmpty()) {
        m_dataPath = customDataPath;
        const QDir dir = QFileInfo(customDataPath).dir();
        m_prefsPath = dir.filePath(QStringLiteral("prefs.json"));
        m_backupDir = dir.filePath(QStringLiteral("backups"));
    } else {
        const QString base = QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation)
            + QStringLiteral("/dmon-notes");
        QDir().mkpath(base);
        m_dataPath = base + QStringLiteral("/notes.json");
        m_prefsPath = base + QStringLiteral("/prefs.json");
        m_backupDir = base + QStringLiteral("/backups");
    }
    m_tokenFile = QStandardPaths::writableLocation(QStandardPaths::GenericConfigLocation)
        + QStringLiteral("/dmon/theme/tokens.json");
    m_deviceName = QHostInfo::localHostName();
    if (m_deviceName.isEmpty()) {
        m_deviceName = QStringLiteral("Dmon Desktop");
    }

    loadBundledThemes();
    loadPreferences();
    if (m_deviceId.isEmpty()) {
        m_deviceId = QStringLiteral("desk-") + newUuid().left(12);
    }
    if (m_syncPin.isEmpty()) {
        m_syncPin = QString::number(100000 + QRandomGenerator::global()->bounded(900000));
    }
    savePreferences();
    load(false);

    connect(&m_watcher, &QFileSystemWatcher::fileChanged, this, [this](const QString &path) {
        if (path == m_dataPath) {
            if (m_ignoreNextFileChange) {
                m_ignoreNextFileChange = false;
                watchThemeFiles();
                return;
            }
            // Reload changes made by Dmon Tools popup / CLI and broadcast live to phone!
            load(true);
        }
        watchThemeFiles();
        refreshTheme();
    });
    connect(&m_watcher, &QFileSystemWatcher::directoryChanged, this, [this](const QString &) {
        watchThemeFiles();
        refreshTheme();
    });
    watchThemeFiles();
    refreshTheme();
}

qint64 NoteStore::nowMs() { return QDateTime::currentMSecsSinceEpoch(); }
QString NoteStore::newUuid() { return QUuid::createUuid().toString(QUuid::WithoutBraces); }

QString NoteStore::normalizeDate(const QString &date)
{
    const QDate parsed = QDate::fromString(date.trimmed(), Qt::ISODate);
    return parsed.isValid() ? parsed.toString(Qt::ISODate) : QDate::currentDate().toString(Qt::ISODate);
}

QString NoteStore::normalizePath(const QString &pathOrUrl)
{
    return pathOrUrl.startsWith(QStringLiteral("file://")) ? QUrl(pathOrUrl).toLocalFile() : pathOrUrl;
}

bool NoteStore::headingEquals(const QString &a, const QString &b)
{
    return a.trimmed().compare(b.trimmed(), Qt::CaseInsensitive) == 0;
}

QString NoteStore::contentHash(const QVariantMap &note)
{
    const QString material = note.value(QStringLiteral("title")).toString().trimmed()
        + QLatin1Char('\x1f')
        + note.value(QStringLiteral("body")).toString();
    return QString::fromLatin1(QCryptographicHash::hash(material.toUtf8(), QCryptographicHash::Sha256).toHex().left(16));
}

QVariantList NoteStore::notes() const { return m_notes; }
QStringList NoteStore::headings() const { return m_headings; }

QVariantMap NoteStore::dateCounts() const
{
    QVariantMap counts;
    for (const QVariant &entry : m_notes) {
        const QVariantMap note = entry.toMap();
        if (note.value(QStringLiteral("archived")).toBool()) {
            continue;
        }
        const QString date = note.value(QStringLiteral("date")).toString();
        counts.insert(date, counts.value(date).toInt() + 1);
    }
    return counts;
}

QVariantMap NoteStore::theme() const { return m_activeTheme; }
QString NoteStore::themeChoice() const { return m_themeChoice; }
QVariantList NoteStore::availableThemes() const { return m_bundledThemes; }
QString NoteStore::todayDate() const { return QDate::currentDate().toString(Qt::ISODate); }
QString NoteStore::dataPath() const { return m_dataPath; }
QString NoteStore::deviceId() const { return m_deviceId; }
QString NoteStore::deviceName() const { return m_deviceName; }
bool NoteStore::syncEnabled() const { return m_syncEnabled; }
int NoteStore::syncPort() const { return m_syncPort; }
QString NoteStore::syncPin() const { return m_syncPin; }
QString NoteStore::syncStatus() const { return m_syncStatus; }
bool NoteStore::duplexConnected() const { return !m_connectedPeers.isEmpty(); }
QVariantList NoteStore::connectedPeers() const { return m_connectedPeers; }

int NoteStore::conflictCount() const
{
    int count = 0;
    for (const QVariant &v : m_notes) {
        const QVariantList conflicts = v.toMap().value(QStringLiteral("conflicts")).toList();
        count += conflicts.size();
    }
    return count;
}

QStringList NoteStore::localAddresses() const
{
    QStringList urls;
    const auto interfaces = QNetworkInterface::allInterfaces();
    for (const auto &iface : interfaces) {
        if (!(iface.flags() & QNetworkInterface::IsUp)
            || !(iface.flags() & QNetworkInterface::IsRunning)
            || (iface.flags() & QNetworkInterface::IsLoopBack)) {
            continue;
        }
        for (const auto &entry : iface.addressEntries()) {
            const QHostAddress addr = entry.ip();
            if (addr.protocol() == QAbstractSocket::IPv4Protocol && !addr.isLoopback()) {
                urls.append(QStringLiteral("%1:%2").arg(addr.toString()).arg(m_syncPort));
            }
        }
    }
    if (urls.isEmpty()) {
        urls.append(QStringLiteral("127.0.0.1:%1").arg(m_syncPort));
    }
    return urls;
}

QVariantList NoteStore::sortNotes(QVariantList list)
{
    std::stable_sort(list.begin(), list.end(), [](const QVariant &a, const QVariant &b) {
        const QVariantMap ma = a.toMap();
        const QVariantMap mb = b.toMap();
        const bool pa = ma.value(QStringLiteral("pinned")).toBool();
        const bool pb = mb.value(QStringLiteral("pinned")).toBool();
        if (pa != pb) {
            return pa;
        }
        const QString da = ma.value(QStringLiteral("date")).toString();
        const QString db = mb.value(QStringLiteral("date")).toString();
        if (da != db) {
            return da > db;
        }
        return ma.value(QStringLiteral("updatedAt")).toLongLong()
            > mb.value(QStringLiteral("updatedAt")).toLongLong();
    });
    return list;
}

void NoteStore::seedDefaults()
{
    const QString today = todayDate();
    const QString tomorrow = QDate::currentDate().addDays(1).toString(Qt::ISODate);
    const qint64 ts = nowMs();

    m_headings = {
        QStringLiteral("General"),
        QStringLiteral("Work"),
        QStringLiteral("Ideas"),
        QStringLiteral("Errands")
    };

    auto makeNote = [this, ts](const QString &date,
                               const QString &heading,
                               const QString &title,
                               const QString &body,
                               const QString &color,
                               bool pinned,
                               const QVariantList &checklist = QVariantList()) {
        QVariantMap n;
        n.insert(QStringLiteral("id"), newUuid());
        n.insert(QStringLiteral("date"), date);
        n.insert(QStringLiteral("heading"), heading);
        n.insert(QStringLiteral("title"), title);
        n.insert(QStringLiteral("body"), body);
        n.insert(QStringLiteral("color"), color);
        n.insert(QStringLiteral("pinned"), pinned);
        n.insert(QStringLiteral("archived"), false);
        n.insert(QStringLiteral("checklist"), checklist);
        n.insert(QStringLiteral("conflicts"), QVariantList());
        n.insert(QStringLiteral("rev"), 1);
        n.insert(QStringLiteral("updatedBy"), m_deviceId);
        n.insert(QStringLiteral("createdAt"), ts);
        n.insert(QStringLiteral("updatedAt"), ts);
        return n;
    };

    auto check = [ts](const QString &text, bool done) {
        QVariantMap c;
        c.insert(QStringLiteral("id"), newUuid());
        c.insert(QStringLiteral("text"), text);
        c.insert(QStringLiteral("done"), done);
        c.insert(QStringLiteral("updatedAt"), ts);
        c.insert(QStringLiteral("deleted"), false);
        return c;
    };

    m_notes.clear();
    m_notes.append(makeNote(
        today,
        QStringLiteral("General"),
        QStringLiteral("Welcome to Dmon Notes"),
        QStringLiteral("Organize sticky notes by date and heading.\n\nTip: In quick capture, start with #Work or #Ideas to file a note instantly. Use the pop-out icon to float a note on your desktop, or open Dmon Tools -> Sticky Notes anytime."),
        QStringLiteral("lime"),
        true));
    m_notes.append(makeNote(
        today,
        QStringLiteral("Work"),
        QStringLiteral("Today's checklist"),
        QStringLiteral("Track bite-sized tasks right inside a sticky note."),
        QStringLiteral("blue"),
        false,
        {
            check(QStringLiteral("Review daily notes & headings"), true),
            check(QStringLiteral("Try Dmon Tools -> Sticky Notes"), false),
            check(QStringLiteral("Connect phone for live full-duplex sync"), false)
        }));
    m_notes.append(makeNote(
        tomorrow,
        QStringLiteral("Ideas"),
        QStringLiteral("Upcoming sketch"),
        QStringLiteral("Notes filed for future dates stay tucked under their date in the calendar until you need them."),
        QStringLiteral("violet"),
        false));

    m_notes = sortNotes(m_notes);
    m_storeUpdatedAt = ts;
    save(false);
}

void NoteStore::load(bool fromExternalChange)
{
    QFile file(m_dataPath);
    if (!file.exists()) {
        seedDefaults();
        return;
    }
    if (!file.open(QIODevice::ReadOnly)) {
        return;
    }
    const QJsonDocument doc = QJsonDocument::fromJson(file.readAll());
    if (!doc.isObject()) {
        // Recover from backup if file was ever truncated/corrupted
        QFile bak(m_dataPath + QStringLiteral(".bak"));
        if (!bak.open(QIODevice::ReadOnly)) {
            return;
        }
        const QJsonDocument bakDoc = QJsonDocument::fromJson(bak.readAll());
        if (!bakDoc.isObject()) {
            return;
        }
        const QJsonObject root = bakDoc.object();
        mergePayload(root, false);
        emit toastRequested(QStringLiteral("Recovered notes from backup snapshot."), false);
        return;
    }
    const QJsonObject root = doc.object();
    if (fromExternalChange) {
        // Safely merge external edits (e.g. from Dmon Tools popup) without losing in-memory state,
        // and broadcast deltas to connected phone over full-duplex!
        mergePayload(root, true);
        return;
    }

    m_storeUpdatedAt = root.value(QStringLiteral("updatedAt")).toVariant().toLongLong();
    QStringList parsedHeadings;
    for (const QJsonValue &val : root.value(QStringLiteral("headings")).toArray()) {
        const QString h = val.toString().trimmed();
        if (!h.isEmpty() && !parsedHeadings.contains(h, Qt::CaseInsensitive)) {
            parsedHeadings.append(h);
        }
    }
    if (parsedHeadings.isEmpty()) {
        parsedHeadings.append(QStringLiteral("General"));
    }

    QVariantList parsedNotes;
    for (const QJsonValue &val : root.value(QStringLiteral("notes")).toArray()) {
        if (!val.isObject()) {
            continue;
        }
        QVariantMap n = val.toObject().toVariantMap();
        if (n.value(QStringLiteral("id")).toString().isEmpty()) {
            n.insert(QStringLiteral("id"), newUuid());
        }
        n.insert(QStringLiteral("date"), normalizeDate(n.value(QStringLiteral("date")).toString()));
        QString h = n.value(QStringLiteral("heading")).toString().trimmed();
        if (h.isEmpty()) {
            h = QStringLiteral("General");
        }
        n.insert(QStringLiteral("heading"), h);
        if (!n.contains(QStringLiteral("rev"))) {
            n.insert(QStringLiteral("rev"), 1);
        }
        if (!n.contains(QStringLiteral("conflicts"))) {
            n.insert(QStringLiteral("conflicts"), QVariantList());
        }
        if (!n.contains(QStringLiteral("updatedBy"))) {
            n.insert(QStringLiteral("updatedBy"), m_deviceId);
        }
        if (!parsedHeadings.contains(h, Qt::CaseInsensitive)) {
            parsedHeadings.append(h);
        }
        parsedNotes.append(n);
    }

    m_tombstones.clear();
    const QJsonObject tombs = root.value(QStringLiteral("tombstones")).toObject();
    for (auto it = tombs.begin(); it != tombs.end(); ++it) {
        Tombstone t;
        if (it.value().isObject()) {
            const QJsonObject o = it.value().toObject();
            t.at = o.value(QStringLiteral("at")).toVariant().toLongLong();
            t.rev = o.value(QStringLiteral("rev")).toVariant().toLongLong();
            t.by = o.value(QStringLiteral("by")).toString();
        } else {
            t.at = it.value().toVariant().toLongLong();
        }
        m_tombstones.insert(it.key(), t);
    }

    m_headings = parsedHeadings;
    m_notes = sortNotes(parsedNotes);
    emit headingsChanged();
    emit notesChanged();
}

void NoteStore::backupFile() const
{
    if (!QFileInfo::exists(m_dataPath)) {
        return;
    }
    const QString rolling = m_dataPath + QStringLiteral(".bak");
    QFile::remove(rolling);
    QFile::copy(m_dataPath, rolling);

    QDir dir(m_backupDir);
    dir.mkpath(QStringLiteral("."));
    const QString daily = dir.filePath(QStringLiteral("notes-%1.json").arg(todayDate()));
    if (!QFileInfo::exists(daily)) {
        QFile::copy(m_dataPath, daily);
    }
    // Retain up to 7 daily backup snapshots
    QStringList files = dir.entryList({QStringLiteral("notes-*.json")}, QDir::Files, QDir::Name);
    while (files.size() > 7) {
        dir.remove(files.takeFirst());
    }
}

void NoteStore::save(bool createBackup)
{
    QDir().mkpath(QFileInfo(m_dataPath).absolutePath());
    if (createBackup) {
        backupFile();
    }
    m_storeUpdatedAt = nowMs();
    QSaveFile file(m_dataPath);
    if (!file.open(QIODevice::WriteOnly | QIODevice::Truncate)) {
        return;
    }
    file.write(QJsonDocument(toJsonObject()).toJson(QJsonDocument::Indented));
    m_ignoreNextFileChange = true;
    file.commit();
}

QJsonObject NoteStore::toJsonObject() const
{
    QJsonObject root;
    root.insert(QStringLiteral("version"), 2);
    root.insert(QStringLiteral("deviceId"), m_deviceId);
    root.insert(QStringLiteral("deviceName"), m_deviceName);
    root.insert(QStringLiteral("updatedAt"), m_storeUpdatedAt);

    QJsonArray headingsArr;
    for (const QString &h : m_headings) {
        headingsArr.append(h);
    }
    root.insert(QStringLiteral("headings"), headingsArr);

    QJsonArray notesArr;
    for (const QVariant &entry : m_notes) {
        notesArr.append(QJsonObject::fromVariantMap(entry.toMap()));
    }
    root.insert(QStringLiteral("notes"), notesArr);

    QJsonObject tombsObj;
    for (auto it = m_tombstones.begin(); it != m_tombstones.end(); ++it) {
        QJsonObject t;
        t.insert(QStringLiteral("at"), it.value().at);
        t.insert(QStringLiteral("rev"), it.value().rev);
        t.insert(QStringLiteral("by"), it.value().by);
        tombsObj.insert(it.key(), t);
    }
    root.insert(QStringLiteral("tombstones"), tombsObj);
    return root;
}

QVariantList NoteStore::mergeChecklists(const QVariantList &localList, const QVariantList &remoteList)
{
    QList<QString> order;
    QMap<QString, QVariantMap> items;

    auto ingest = [&](const QVariantList &src) {
        for (const QVariant &v : src) {
            QVariantMap item = v.toMap();
            const QString id = item.value(QStringLiteral("id")).toString();
            if (id.isEmpty()) {
                continue;
            }
            if (!items.contains(id)) {
                order.append(id);
                items.insert(id, item);
            } else {
                const QVariantMap cur = items.value(id);
                const qint64 curTs = cur.value(QStringLiteral("updatedAt")).toLongLong();
                const qint64 incTs = item.value(QStringLiteral("updatedAt")).toLongLong();
                if (incTs > curTs) {
                    items.insert(id, item);
                } else if (incTs == curTs && item.value(QStringLiteral("deleted")).toBool()) {
                    // Prefer keeping data unless explicitly deleted later
                    // If same timestamp, non-deleted wins to prevent accidental data loss
                }
            }
        }
    };
    ingest(localList);
    ingest(remoteList);

    QVariantList merged;
    for (const QString &id : order) {
        merged.append(items.value(id));
    }
    return merged;
}

bool NoteStore::mergeNoteMaps(QVariantMap &target, const QVariantMap &incoming, bool &createdConflict)
{
    createdConflict = false;
    const qint64 localTs = target.value(QStringLiteral("updatedAt")).toLongLong();
    const qint64 remoteTs = incoming.value(QStringLiteral("updatedAt")).toLongLong();
    const qint64 localRev = target.value(QStringLiteral("rev")).toLongLong();
    const qint64 remoteRev = incoming.value(QStringLiteral("rev")).toLongLong();
    const QString localBy = target.value(QStringLiteral("updatedBy")).toString();
    const QString remoteBy = incoming.value(QStringLiteral("updatedBy")).toString();

    if (remoteTs == localTs && remoteRev == localRev && contentHash(target) == contentHash(incoming)) {
        // Still merge checklist items & conflicts idempotently
        const QVariantList mergedChecks = mergeChecklists(
            target.value(QStringLiteral("checklist")).toList(),
            incoming.value(QStringLiteral("checklist")).toList());
        if (mergedChecks != target.value(QStringLiteral("checklist")).toList()) {
            target.insert(QStringLiteral("checklist"), mergedChecks);
            return true;
        }
        return false;
    }

    const QString localHash = contentHash(target);
    const QString remoteHash = contentHash(incoming);
    const bool textDiffers = localHash != remoteHash;
    const bool differentAuthors = !localBy.isEmpty() && !remoteBy.isEmpty() && localBy != remoteBy;
    // Detect concurrent divergent edits: both modified by different devices with identical rev OR within a 5-min offline window
    const bool concurrentEdit = textDiffers && differentAuthors &&
        (remoteRev == localRev || qAbs(remoteTs - localTs) < 5 * 60 * 1000);

    const bool remoteWins = (remoteRev > localRev)
        || (remoteRev == localRev && remoteTs > localTs)
        || (remoteRev == localRev && remoteTs == localTs && remoteBy > localBy);

    // Union merge conflicts list by id so zero conflict copies are ever lost
    QMap<QString, QVariantMap> conflictsMap;
    for (const QVariant &cv : target.value(QStringLiteral("conflicts")).toList()) {
        const QVariantMap cm = cv.toMap();
        conflictsMap.insert(cm.value(QStringLiteral("id")).toString(), cm);
    }
    for (const QVariant &cv : incoming.value(QStringLiteral("conflicts")).toList()) {
        const QVariantMap cm = cv.toMap();
        conflictsMap.insert(cm.value(QStringLiteral("id")).toString(), cm);
    }

    QVariantMap merged = remoteWins ? incoming : target;
    const QVariantMap loser = remoteWins ? target : incoming;

    if (concurrentEdit) {
        // Preserve the non-winning version inside conflicts[] instead of discarding it!
        const QString loserHash = contentHash(loser);
        bool alreadySaved = false;
        for (const QVariantMap &cm : conflictsMap.values()) {
            if (cm.value(QStringLiteral("hash")).toString() == loserHash) {
                alreadySaved = true;
                break;
            }
        }
        if (!alreadySaved && (!loser.value(QStringLiteral("title")).toString().isEmpty()
                              || !loser.value(QStringLiteral("body")).toString().isEmpty())) {
            QVariantMap copy;
            copy.insert(QStringLiteral("id"), newUuid());
            copy.insert(QStringLiteral("hash"), loserHash);
            copy.insert(QStringLiteral("title"), loser.value(QStringLiteral("title")).toString());
            copy.insert(QStringLiteral("body"), loser.value(QStringLiteral("body")).toString());
            copy.insert(QStringLiteral("savedAt"), loser.value(QStringLiteral("updatedAt")).toLongLong());
            copy.insert(QStringLiteral("device"), loser.value(QStringLiteral("updatedBy")).toString());
            conflictsMap.insert(copy.value(QStringLiteral("id")).toString(), copy);
            createdConflict = true;
        }
    }

    merged.insert(QStringLiteral("checklist"),
                  mergeChecklists(target.value(QStringLiteral("checklist")).toList(),
                                  incoming.value(QStringLiteral("checklist")).toList()));
    QVariantList conflictsOut;
    for (const QVariantMap &cm : conflictsMap.values()) {
        conflictsOut.append(cm);
    }
    merged.insert(QStringLiteral("conflicts"), conflictsOut);
    merged.insert(QStringLiteral("date"), normalizeDate(merged.value(QStringLiteral("date")).toString()));
    merged.insert(QStringLiteral("rev"), qMax(localRev, remoteRev));
    target = merged;
    return true;
}

QVariantMap NoteStore::mergePayload(const QJsonObject &incoming, bool broadcastDelta)
{
    int added = 0;
    int updated = 0;
    int deleted = 0;
    int conflicts = 0;

    bool headingsDirty = false;
    for (const QJsonValue &val : incoming.value(QStringLiteral("headings")).toArray()) {
        const QString h = val.toString().trimmed();
        if (!h.isEmpty() && !m_headings.contains(h, Qt::CaseInsensitive)) {
            m_headings.append(h);
            headingsDirty = true;
        }
    }

    const QJsonObject incTombs = incoming.value(QStringLiteral("tombstones")).toObject();
    for (auto it = incTombs.begin(); it != incTombs.end(); ++it) {
        Tombstone t;
        if (it.value().isObject()) {
            const QJsonObject o = it.value().toObject();
            t.at = o.value(QStringLiteral("at")).toVariant().toLongLong();
            t.rev = o.value(QStringLiteral("rev")).toVariant().toLongLong();
            t.by = o.value(QStringLiteral("by")).toString();
        } else {
            t.at = it.value().toVariant().toLongLong();
        }
        if (!m_tombstones.contains(it.key()) || t.at > m_tombstones.value(it.key()).at) {
            m_tombstones.insert(it.key(), t);
        }
    }

    QMap<QString, QVariantMap> localMap;
    for (const QVariant &v : m_notes) {
        const QVariantMap n = v.toMap();
        localMap.insert(n.value(QStringLiteral("id")).toString(), n);
    }

    QList<QJsonObject> changedNotes;

    for (const QJsonValue &val : incoming.value(QStringLiteral("notes")).toArray()) {
        if (!val.isObject()) {
            continue;
        }
        QVariantMap inc = val.toObject().toVariantMap();
        const QString id = inc.value(QStringLiteral("id")).toString().trimmed();
        if (id.isEmpty()) {
            continue;
        }
        const qint64 incTs = inc.value(QStringLiteral("updatedAt")).toLongLong();
        if (m_tombstones.contains(id) && m_tombstones.value(id).at > incTs) {
            continue;
        }
        inc.insert(QStringLiteral("date"), normalizeDate(inc.value(QStringLiteral("date")).toString()));
        QString h = inc.value(QStringLiteral("heading")).toString().trimmed();
        if (h.isEmpty()) {
            h = QStringLiteral("General");
        }
        inc.insert(QStringLiteral("heading"), h);
        if (!inc.contains(QStringLiteral("rev"))) {
            inc.insert(QStringLiteral("rev"), 1);
        }
        if (!inc.contains(QStringLiteral("conflicts"))) {
            inc.insert(QStringLiteral("conflicts"), QVariantList());
        }
        if (!m_headings.contains(h, Qt::CaseInsensitive)) {
            m_headings.append(h);
            headingsDirty = true;
        }

        if (!localMap.contains(id)) {
            localMap.insert(id, inc);
            m_tombstones.remove(id);
            ++added;
            if (broadcastDelta) {
                changedNotes.append(QJsonObject::fromVariantMap(inc));
            }
        } else {
            QVariantMap merged = localMap.value(id);
            bool madeConflict = false;
            if (mergeNoteMaps(merged, inc, madeConflict)) {
                localMap.insert(id, merged);
                m_tombstones.remove(id);
                ++updated;
                if (madeConflict) {
                    ++conflicts;
                }
                if (broadcastDelta) {
                    changedNotes.append(QJsonObject::fromVariantMap(merged));
                }
            }
        }
    }

    QList<QPair<QString, Tombstone>> newlyDeleted;
    for (auto it = m_tombstones.begin(); it != m_tombstones.end(); ++it) {
        if (localMap.contains(it.key())) {
            const qint64 localTs = localMap.value(it.key()).value(QStringLiteral("updatedAt")).toLongLong();
            if (it.value().at > localTs) {
                localMap.remove(it.key());
                ++deleted;
                if (broadcastDelta) {
                    newlyDeleted.append({it.key(), it.value()});
                }
            }
        }
    }

    m_notes.clear();
    for (auto it = localMap.begin(); it != localMap.end(); ++it) {
        m_notes.append(it.value());
    }
    m_notes = sortNotes(m_notes);
    save(added + updated + deleted > 0);
    if (headingsDirty) {
        emit headingsChanged();
        if (broadcastDelta) {
            emit localHeadingsChanged(m_headings);
        }
    }
    emit notesChanged();

    if (broadcastDelta) {
        for (const auto &obj : changedNotes) {
            emit localNoteUpserted(obj);
        }
        for (const auto &pair : newlyDeleted) {
            emit localNoteDeleted(pair.first, pair.second.at, pair.second.by, pair.second.rev);
        }
    }

    QVariantMap summary;
    summary.insert(QStringLiteral("added"), added);
    summary.insert(QStringLiteral("updated"), updated);
    summary.insert(QStringLiteral("deleted"), deleted);
    summary.insert(QStringLiteral("conflicts"), conflicts);
    summary.insert(QStringLiteral("total"), m_notes.size());
    return summary;
}

QVariantMap NoteStore::mergeSingleNote(const QJsonObject &incomingNote, bool fromRemote)
{
    QVariantMap inc = incomingNote.toVariantMap();
    const QString id = inc.value(QStringLiteral("id")).toString().trimmed();
    if (id.isEmpty()) {
        return QVariantMap();
    }
    const qint64 incTs = inc.value(QStringLiteral("updatedAt")).toLongLong();
    if (m_tombstones.contains(id) && m_tombstones.value(id).at > incTs) {
        return QVariantMap();
    }
    inc.insert(QStringLiteral("date"), normalizeDate(inc.value(QStringLiteral("date")).toString()));
    QString h = inc.value(QStringLiteral("heading")).toString().trimmed();
    if (h.isEmpty()) {
        h = QStringLiteral("General");
    }
    inc.insert(QStringLiteral("heading"), h);
    if (!m_headings.contains(h, Qt::CaseInsensitive)) {
        m_headings.append(h);
        emit headingsChanged();
    }

    bool found = false;
    bool madeConflict = false;
    QVariantMap result = inc;
    for (int i = 0; i < m_notes.size(); ++i) {
        QVariantMap cur = m_notes.at(i).toMap();
        if (cur.value(QStringLiteral("id")).toString() == id) {
            found = true;
            if (!mergeNoteMaps(cur, inc, madeConflict)) {
                return cur;
            }
            m_notes[i] = cur;
            result = cur;
            break;
        }
    }
    if (!found) {
        m_notes.prepend(inc);
    }
    m_tombstones.remove(id);
    m_notes = sortNotes(m_notes);
    save(true);
    emit notesChanged();
    if (madeConflict && fromRemote) {
        emit toastRequested(QStringLiteral("Conflict preserved on \"%1\"").arg(
                                result.value(QStringLiteral("title")).toString().isEmpty()
                                    ? QStringLiteral("Untitled")
                                    : result.value(QStringLiteral("title")).toString()),
                            false);
    }
    if (!fromRemote) {
        emit localNoteUpserted(QJsonObject::fromVariantMap(result));
    }
    return result;
}

bool NoteStore::applyRemoteDelete(const QString &id, qint64 deletedAt, const QString &deletedBy, qint64 deletedRev)
{
    if (id.isEmpty()) {
        return false;
    }
    Tombstone existing = m_tombstones.value(id);
    if (deletedAt >= existing.at) {
        m_tombstones.insert(id, Tombstone{deletedAt, deletedRev, deletedBy});
    }
    for (int i = 0; i < m_notes.size(); ++i) {
        const QVariantMap n = m_notes.at(i).toMap();
        if (n.value(QStringLiteral("id")).toString() == id) {
            if (deletedAt > n.value(QStringLiteral("updatedAt")).toLongLong()) {
                m_notes.removeAt(i);
                save(true);
                emit notesChanged();
                return true;
            }
            return false;
        }
    }
    save(false);
    return false;
}

QString NoteStore::addNote(const QString &date,
                           const QString &heading,
                           const QString &title,
                           const QString &body,
                           const QString &color,
                           const QVariantList &checklist)
{
    const QString normDate = normalizeDate(date);
    QString cleanHeading = heading.trimmed();
    if (cleanHeading.isEmpty()) {
        cleanHeading = QStringLiteral("General");
    }
    if (!m_headings.contains(cleanHeading, Qt::CaseInsensitive)) {
        m_headings.append(cleanHeading);
        emit headingsChanged();
        emit localHeadingsChanged(m_headings);
    } else {
        for (const QString &h : m_headings) {
            if (headingEquals(h, cleanHeading)) {
                cleanHeading = h;
                break;
            }
        }
    }

    const qint64 ts = nowMs();
    const QString id = newUuid();
    QVariantMap note;
    note.insert(QStringLiteral("id"), id);
    note.insert(QStringLiteral("date"), normDate);
    note.insert(QStringLiteral("heading"), cleanHeading);
    note.insert(QStringLiteral("title"), title.trimmed());
    note.insert(QStringLiteral("body"), body);
    note.insert(QStringLiteral("color"), color.isEmpty() ? QStringLiteral("default") : color);
    note.insert(QStringLiteral("pinned"), false);
    note.insert(QStringLiteral("archived"), false);
    note.insert(QStringLiteral("checklist"), checklist);
    note.insert(QStringLiteral("conflicts"), QVariantList());
    note.insert(QStringLiteral("rev"), 1);
    note.insert(QStringLiteral("updatedBy"), m_deviceId);
    note.insert(QStringLiteral("createdAt"), ts);
    note.insert(QStringLiteral("updatedAt"), ts);

    m_notes.prepend(note);
    m_notes = sortNotes(m_notes);
    m_tombstones.remove(id);
    save(false);
    emit notesChanged();
    emit localNoteUpserted(QJsonObject::fromVariantMap(note));
    return id;
}

QString NoteStore::quickCapture(const QString &date,
                                const QString &defaultHeading,
                                const QString &rawText)
{
    QString text = rawText.trimmed();
    if (text.isEmpty()) {
        return QString();
    }
    QString heading = defaultHeading.trimmed().isEmpty() ? QStringLiteral("General") : defaultHeading.trimmed();
    if (text.startsWith(QLatin1Char('#'))) {
        const int space = text.indexOf(QLatin1Char(' '));
        if (space > 1) {
            heading = text.mid(1, space - 1).trimmed();
            text = text.mid(space + 1).trimmed();
        }
    }
    if (text.isEmpty()) {
        return QString();
    }

    const qint64 ts = nowMs();
    QVariantList checklist;
    QString title;
    QString body;
    if (text.startsWith(QStringLiteral("- [ ] ")) || text.startsWith(QStringLiteral("[ ] "))) {
        const QString item = text.startsWith(QStringLiteral("- ")) ? text.mid(6).trimmed() : text.mid(4).trimmed();
        QVariantMap c;
        c.insert(QStringLiteral("id"), newUuid());
        c.insert(QStringLiteral("text"), item);
        c.insert(QStringLiteral("done"), false);
        c.insert(QStringLiteral("updatedAt"), ts);
        c.insert(QStringLiteral("deleted"), false);
        checklist.append(c);
        title = item;
    } else {
        const int nl = text.indexOf(QLatin1Char('\n'));
        if (nl >= 0) {
            title = text.left(nl).trimmed();
            body = text.mid(nl + 1).trimmed();
        } else if (text.size() <= 54) {
            title = text;
        } else {
            title = text.left(48).trimmed() + QStringLiteral("...");
            body = text;
        }
    }
    return addNote(date, heading, title, body, QStringLiteral("default"), checklist);
}

bool NoteStore::updateNote(const QString &id, const QVariantMap &fields)
{
    for (int i = 0; i < m_notes.size(); ++i) {
        QVariantMap n = m_notes.at(i).toMap();
        if (n.value(QStringLiteral("id")).toString() != id) {
            continue;
        }
        bool headingChanged = false;
        for (auto it = fields.begin(); it != fields.end(); ++it) {
            if (it.key() == QStringLiteral("id") || it.key() == QStringLiteral("createdAt")) {
                continue;
            }
            if (it.key() == QStringLiteral("date")) {
                n.insert(QStringLiteral("date"), normalizeDate(it.value().toString()));
            } else if (it.key() == QStringLiteral("heading")) {
                QString h = it.value().toString().trimmed();
                if (h.isEmpty()) {
                    h = QStringLiteral("General");
                }
                if (!m_headings.contains(h, Qt::CaseInsensitive)) {
                    m_headings.append(h);
                    headingChanged = true;
                }
                n.insert(QStringLiteral("heading"), h);
            } else {
                n.insert(it.key(), it.value());
            }
        }
        n.insert(QStringLiteral("rev"), n.value(QStringLiteral("rev")).toLongLong() + 1);
        n.insert(QStringLiteral("updatedBy"), m_deviceId);
        n.insert(QStringLiteral("updatedAt"), nowMs());
        m_notes[i] = n;
        m_notes = sortNotes(m_notes);
        save(false);
        if (headingChanged) {
            emit headingsChanged();
            emit localHeadingsChanged(m_headings);
        }
        emit notesChanged();
        emit localNoteUpserted(QJsonObject::fromVariantMap(n));
        return true;
    }
    return false;
}

QVariantMap NoteStore::deleteNote(const QString &id)
{
    for (int i = 0; i < m_notes.size(); ++i) {
        const QVariantMap n = m_notes.at(i).toMap();
        if (n.value(QStringLiteral("id")).toString() == id) {
            const qint64 ts = nowMs();
            const qint64 rev = n.value(QStringLiteral("rev")).toLongLong() + 1;
            m_notes.removeAt(i);
            m_tombstones.insert(id, Tombstone{ts, rev, m_deviceId});
            save(true);
            emit notesChanged();
            emit localNoteDeleted(id, ts, m_deviceId, rev);
            return n;
        }
    }
    return QVariantMap();
}

bool NoteStore::restoreNote(const QVariantMap &noteSnapshot)
{
    const QString id = noteSnapshot.value(QStringLiteral("id")).toString();
    if (id.isEmpty()) {
        return false;
    }
    QVariantMap n = noteSnapshot;
    n.insert(QStringLiteral("rev"), n.value(QStringLiteral("rev")).toLongLong() + 1);
    n.insert(QStringLiteral("updatedBy"), m_deviceId);
    n.insert(QStringLiteral("updatedAt"), nowMs());
    m_tombstones.remove(id);
    const QString h = n.value(QStringLiteral("heading")).toString().trimmed();
    if (!h.isEmpty() && !m_headings.contains(h, Qt::CaseInsensitive)) {
        m_headings.append(h);
        emit headingsChanged();
        emit localHeadingsChanged(m_headings);
    }
    m_notes.prepend(n);
    m_notes = sortNotes(m_notes);
    save(false);
    emit notesChanged();
    emit localNoteUpserted(QJsonObject::fromVariantMap(n));
    return true;
}

QString NoteStore::duplicateNote(const QString &id)
{
    const QVariantMap src = noteById(id);
    if (src.isEmpty()) {
        return QString();
    }
    const qint64 ts = nowMs();
    QVariantList copyChecks;
    for (const QVariant &cv : src.value(QStringLiteral("checklist")).toList()) {
        QVariantMap c = cv.toMap();
        if (c.value(QStringLiteral("deleted")).toBool()) {
            continue;
        }
        c.insert(QStringLiteral("id"), newUuid());
        c.insert(QStringLiteral("updatedAt"), ts);
        copyChecks.append(c);
    }
    const QString title = src.value(QStringLiteral("title")).toString();
    return addNote(
        src.value(QStringLiteral("date")).toString(),
        src.value(QStringLiteral("heading")).toString(),
        title.isEmpty() ? QString() : title + QStringLiteral(" (copy)"),
        src.value(QStringLiteral("body")).toString(),
        src.value(QStringLiteral("color")).toString(),
        copyChecks);
}

bool NoteStore::moveNote(const QString &id, const QString &newDate, const QString &newHeading)
{
    QVariantMap fields;
    if (!newDate.isEmpty()) {
        fields.insert(QStringLiteral("date"), newDate);
    }
    if (!newHeading.isEmpty()) {
        fields.insert(QStringLiteral("heading"), newHeading);
    }
    return updateNote(id, fields);
}

bool NoteStore::togglePin(const QString &id)
{
    const QVariantMap n = noteById(id);
    return !n.isEmpty() && updateNote(id, {{QStringLiteral("pinned"), !n.value(QStringLiteral("pinned")).toBool()}});
}

bool NoteStore::toggleArchive(const QString &id)
{
    const QVariantMap n = noteById(id);
    return !n.isEmpty() && updateNote(id, {{QStringLiteral("archived"), !n.value(QStringLiteral("archived")).toBool()}});
}

bool NoteStore::setColor(const QString &id, const QString &color)
{
    return updateNote(id, {{QStringLiteral("color"), color}});
}

bool NoteStore::addCheckItem(const QString &noteId, const QString &text)
{
    const QString clean = text.trimmed();
    if (clean.isEmpty()) {
        return false;
    }
    const QVariantMap n = noteById(noteId);
    if (n.isEmpty()) {
        return false;
    }
    QVariantList list = n.value(QStringLiteral("checklist")).toList();
    QVariantMap item;
    item.insert(QStringLiteral("id"), newUuid());
    item.insert(QStringLiteral("text"), clean);
    item.insert(QStringLiteral("done"), false);
    item.insert(QStringLiteral("updatedAt"), nowMs());
    item.insert(QStringLiteral("deleted"), false);
    list.append(item);
    return updateNote(noteId, {{QStringLiteral("checklist"), list}});
}

bool NoteStore::toggleCheckItem(const QString &noteId, const QString &itemId)
{
    const QVariantMap n = noteById(noteId);
    if (n.isEmpty()) {
        return false;
    }
    QVariantList list = n.value(QStringLiteral("checklist")).toList();
    for (int i = 0; i < list.size(); ++i) {
        QVariantMap item = list.at(i).toMap();
        if (item.value(QStringLiteral("id")).toString() == itemId) {
            item.insert(QStringLiteral("done"), !item.value(QStringLiteral("done")).toBool());
            item.insert(QStringLiteral("updatedAt"), nowMs());
            list[i] = item;
            return updateNote(noteId, {{QStringLiteral("checklist"), list}});
        }
    }
    return false;
}

bool NoteStore::updateCheckItemText(const QString &noteId, const QString &itemId, const QString &text)
{
    const QVariantMap n = noteById(noteId);
    if (n.isEmpty()) {
        return false;
    }
    QVariantList list = n.value(QStringLiteral("checklist")).toList();
    for (int i = 0; i < list.size(); ++i) {
        QVariantMap item = list.at(i).toMap();
        if (item.value(QStringLiteral("id")).toString() == itemId) {
            item.insert(QStringLiteral("text"), text.trimmed());
            item.insert(QStringLiteral("updatedAt"), nowMs());
            list[i] = item;
            return updateNote(noteId, {{QStringLiteral("checklist"), list}});
        }
    }
    return false;
}

bool NoteStore::removeCheckItem(const QString &noteId, const QString &itemId)
{
    const QVariantMap n = noteById(noteId);
    if (n.isEmpty()) {
        return false;
    }
    QVariantList list = n.value(QStringLiteral("checklist")).toList();
    for (int i = 0; i < list.size(); ++i) {
        QVariantMap item = list.at(i).toMap();
        if (item.value(QStringLiteral("id")).toString() == itemId) {
            // Soft-tombstone so concurrent sync never resurrects a deleted check item
            item.insert(QStringLiteral("deleted"), true);
            item.insert(QStringLiteral("updatedAt"), nowMs());
            list[i] = item;
            return updateNote(noteId, {{QStringLiteral("checklist"), list}});
        }
    }
    return false;
}

bool NoteStore::resolveConflictRestore(const QString &noteId, const QString &conflictId)
{
    const QVariantMap n = noteById(noteId);
    if (n.isEmpty()) {
        return false;
    }
    QVariantList conflicts = n.value(QStringLiteral("conflicts")).toList();
    for (int i = 0; i < conflicts.size(); ++i) {
        const QVariantMap c = conflicts.at(i).toMap();
        if (c.value(QStringLiteral("id")).toString() == conflictId) {
            conflicts.removeAt(i);
            return updateNote(noteId, {
                {QStringLiteral("title"), c.value(QStringLiteral("title")).toString()},
                {QStringLiteral("body"), c.value(QStringLiteral("body")).toString()},
                {QStringLiteral("conflicts"), conflicts}
            });
        }
    }
    return false;
}

bool NoteStore::resolveConflictDismiss(const QString &noteId, const QString &conflictId)
{
    const QVariantMap n = noteById(noteId);
    if (n.isEmpty()) {
        return false;
    }
    QVariantList conflicts = n.value(QStringLiteral("conflicts")).toList();
    for (int i = 0; i < conflicts.size(); ++i) {
        if (conflicts.at(i).toMap().value(QStringLiteral("id")).toString() == conflictId) {
            conflicts.removeAt(i);
            return updateNote(noteId, {{QStringLiteral("conflicts"), conflicts}});
        }
    }
    return false;
}

bool NoteStore::resolveConflictSplit(const QString &noteId, const QString &conflictId)
{
    const QVariantMap n = noteById(noteId);
    if (n.isEmpty()) {
        return false;
    }
    QVariantList conflicts = n.value(QStringLiteral("conflicts")).toList();
    for (int i = 0; i < conflicts.size(); ++i) {
        const QVariantMap c = conflicts.at(i).toMap();
        if (c.value(QStringLiteral("id")).toString() == conflictId) {
            const QString ct = c.value(QStringLiteral("title")).toString();
            addNote(n.value(QStringLiteral("date")).toString(),
                    n.value(QStringLiteral("heading")).toString(),
                    ct.isEmpty() ? QStringLiteral("Conflict copy") : ct + QStringLiteral(" (conflict)"),
                    c.value(QStringLiteral("body")).toString(),
                    QStringLiteral("amber"));
            conflicts.removeAt(i);
            updateNote(noteId, {{QStringLiteral("conflicts"), conflicts}});
            return true;
        }
    }
    return false;
}

QVariantMap NoteStore::noteById(const QString &id) const
{
    for (const QVariant &v : m_notes) {
        const QVariantMap n = v.toMap();
        if (n.value(QStringLiteral("id")).toString() == id) {
            return n;
        }
    }
    return QVariantMap();
}

bool NoteStore::addHeading(const QString &name)
{
    const QString clean = name.trimmed();
    if (clean.isEmpty() || m_headings.contains(clean, Qt::CaseInsensitive)) {
        return false;
    }
    m_headings.append(clean);
    save(false);
    emit headingsChanged();
    emit localHeadingsChanged(m_headings);
    return true;
}

bool NoteStore::renameHeading(const QString &oldName, const QString &newName)
{
    const QString cleanNew = newName.trimmed();
    if (cleanNew.isEmpty() || oldName.isEmpty()) {
        return false;
    }
    int idx = -1;
    for (int i = 0; i < m_headings.size(); ++i) {
        if (headingEquals(m_headings.at(i), oldName)) {
            idx = i;
            break;
        }
    }
    if (idx < 0) {
        return false;
    }
    m_headings[idx] = cleanNew;
    const qint64 ts = nowMs();
    QList<QJsonObject> updated;
    for (int i = 0; i < m_notes.size(); ++i) {
        QVariantMap n = m_notes.at(i).toMap();
        if (headingEquals(n.value(QStringLiteral("heading")).toString(), oldName)) {
            n.insert(QStringLiteral("heading"), cleanNew);
            n.insert(QStringLiteral("rev"), n.value(QStringLiteral("rev")).toLongLong() + 1);
            n.insert(QStringLiteral("updatedBy"), m_deviceId);
            n.insert(QStringLiteral("updatedAt"), ts);
            m_notes[i] = n;
            updated.append(QJsonObject::fromVariantMap(n));
        }
    }
    save(true);
    emit headingsChanged();
    emit notesChanged();
    emit localHeadingsChanged(m_headings);
    for (const auto &obj : updated) {
        emit localNoteUpserted(obj);
    }
    return true;
}

bool NoteStore::deleteHeading(const QString &name, const QString &reassignTo)
{
    if (m_headings.size() <= 1) {
        return false;
    }
    int idx = -1;
    for (int i = 0; i < m_headings.size(); ++i) {
        if (headingEquals(m_headings.at(i), name)) {
            idx = i;
            break;
        }
    }
    if (idx < 0) {
        return false;
    }
    QString target = reassignTo.trimmed();
    if (target.isEmpty() || headingEquals(target, name)) {
        target = m_headings.at(idx == 0 ? 1 : 0);
    }
    m_headings.removeAt(idx);
    if (!m_headings.contains(target, Qt::CaseInsensitive)) {
        m_headings.prepend(target);
    }
    const qint64 ts = nowMs();
    QList<QJsonObject> updated;
    for (int i = 0; i < m_notes.size(); ++i) {
        QVariantMap n = m_notes.at(i).toMap();
        if (headingEquals(n.value(QStringLiteral("heading")).toString(), name)) {
            n.insert(QStringLiteral("heading"), target);
            n.insert(QStringLiteral("rev"), n.value(QStringLiteral("rev")).toLongLong() + 1);
            n.insert(QStringLiteral("updatedBy"), m_deviceId);
            n.insert(QStringLiteral("updatedAt"), ts);
            m_notes[i] = n;
            updated.append(QJsonObject::fromVariantMap(n));
        }
    }
    save(true);
    emit headingsChanged();
    emit notesChanged();
    emit localHeadingsChanged(m_headings);
    for (const auto &obj : updated) {
        emit localNoteUpserted(obj);
    }
    return true;
}

bool NoteStore::exportJson(const QString &filePathOrUrl) const
{
    const QString path = normalizePath(filePathOrUrl);
    QSaveFile file(path);
    if (!file.open(QIODevice::WriteOnly | QIODevice::Truncate)) {
        return false;
    }
    file.write(QJsonDocument(toJsonObject()).toJson(QJsonDocument::Indented));
    return file.commit();
}

QVariantMap NoteStore::importJson(const QString &filePathOrUrl)
{
    const QString path = normalizePath(filePathOrUrl);
    QFile file(path);
    if (!file.open(QIODevice::ReadOnly)) {
        return {{QStringLiteral("error"), QStringLiteral("Could not open file.")}};
    }
    const QJsonDocument doc = QJsonDocument::fromJson(file.readAll());
    if (!doc.isObject()) {
        return {{QStringLiteral("error"), QStringLiteral("Invalid Dmon Notes JSON file.")}};
    }
    return mergePayload(doc.object(), true);
}

bool NoteStore::exportMarkdown(const QString &filePathOrUrl,
                               const QString &dateFilter,
                               const QString &headingFilter) const
{
    const QString path = normalizePath(filePathOrUrl);
    QMap<QString, QMap<QString, QVariantList>> grouped;
    for (const QVariant &v : m_notes) {
        const QVariantMap n = v.toMap();
        if (n.value(QStringLiteral("archived")).toBool()) {
            continue;
        }
        const QString d = n.value(QStringLiteral("date")).toString();
        const QString h = n.value(QStringLiteral("heading")).toString();
        if (!dateFilter.isEmpty() && d != dateFilter) {
            continue;
        }
        if (!headingFilter.isEmpty() && !headingEquals(h, headingFilter)) {
            continue;
        }
        grouped[d][h].append(n);
    }

    QString out = QStringLiteral("# Dmon Notes\n\n");
    const auto dates = grouped.keys();
    for (auto dit = dates.rbegin(); dit != dates.rend(); ++dit) {
        out += QStringLiteral("## %1\n\n").arg(*dit);
        const auto &byHeading = grouped[*dit];
        for (auto hit = byHeading.begin(); hit != byHeading.end(); ++hit) {
            out += QStringLiteral("### %1\n\n").arg(hit.key());
            for (const QVariant &nv : hit.value()) {
                const QVariantMap n = nv.toMap();
                const QString title = n.value(QStringLiteral("title")).toString();
                if (!title.isEmpty()) {
                    out += QStringLiteral("#### %1%2\n\n")
                               .arg(n.value(QStringLiteral("pinned")).toBool() ? QStringLiteral("★ ") : QString())
                               .arg(title);
                }
                const QString body = n.value(QStringLiteral("body")).toString().trimmed();
                if (!body.isEmpty()) {
                    out += body + QStringLiteral("\n\n");
                }
                const QVariantList checks = n.value(QStringLiteral("checklist")).toList();
                int emitted = 0;
                for (const QVariant &cv : checks) {
                    const QVariantMap c = cv.toMap();
                    if (c.value(QStringLiteral("deleted")).toBool()) {
                        continue;
                    }
                    out += QStringLiteral("- [%1] %2\n")
                               .arg(c.value(QStringLiteral("done")).toBool() ? QStringLiteral("x") : QStringLiteral(" "))
                               .arg(c.value(QStringLiteral("text")).toString());
                    ++emitted;
                }
                if (emitted > 0) {
                    out += QLatin1Char('\n');
                }
            }
        }
    }

    QSaveFile file(path);
    if (!file.open(QIODevice::WriteOnly | QIODevice::Truncate)) {
        return false;
    }
    file.write(out.toUtf8());
    return file.commit();
}

void NoteStore::copyText(const QString &text) const
{
    if (auto *cb = QGuiApplication::clipboard()) {
        cb->setText(text);
    }
}

QString NoteStore::formatNotePlain(const QString &id) const
{
    const QVariantMap n = noteById(id);
    if (n.isEmpty()) {
        return QString();
    }
    QString out;
    const QString title = n.value(QStringLiteral("title")).toString().trimmed();
    if (!title.isEmpty()) {
        out += title + QLatin1Char('\n');
    }
    out += QStringLiteral("%1 · #%2\n")
               .arg(n.value(QStringLiteral("date")).toString())
               .arg(n.value(QStringLiteral("heading")).toString());
    const QString body = n.value(QStringLiteral("body")).toString().trimmed();
    if (!body.isEmpty()) {
        out += QLatin1Char('\n') + body + QLatin1Char('\n');
    }
    const QVariantList checks = n.value(QStringLiteral("checklist")).toList();
    bool addedHeader = false;
    for (const QVariant &cv : checks) {
        const QVariantMap c = cv.toMap();
        if (c.value(QStringLiteral("deleted")).toBool()) {
            continue;
        }
        if (!addedHeader) {
            out += QLatin1Char('\n');
            addedHeader = true;
        }
        out += QStringLiteral("- [%1] %2\n")
                   .arg(c.value(QStringLiteral("done")).toBool() ? QStringLiteral("x") : QStringLiteral(" "))
                   .arg(c.value(QStringLiteral("text")).toString());
    }
    return out.trimmed();
}

void NoteStore::loadBundledThemes()
{
    m_bundledThemes.clear();
    const QStringList order = {
        QStringLiteral("void"), QStringLiteral("amoled"), QStringLiteral("aurora"),
        QStringLiteral("carbon"), QStringLiteral("cyberpunk"), QStringLiteral("dune"),
        QStringLiteral("dusk"), QStringLiteral("ember"), QStringLiteral("frost"),
        QStringLiteral("clay"), QStringLiteral("minimal"), QStringLiteral("mono")
    };
    for (const QString &id : order) {
        QFile f(QStringLiteral(":/branding/themes/%1.json").arg(id));
        if (f.open(QIODevice::ReadOnly)) {
            const QJsonDocument doc = QJsonDocument::fromJson(f.readAll());
            if (doc.isObject()) {
                m_bundledThemes.append(doc.object().toVariantMap());
            }
        }
    }
}

void NoteStore::watchThemeFiles()
{
    for (const QString &path : {m_tokenFile, m_dataPath}) {
        if (QFileInfo::exists(path) && !m_watcher.files().contains(path)) {
            m_watcher.addPath(path);
        }
        QDir dir = QFileInfo(path).dir();
        while (!dir.exists() && dir.cdUp()) {}
        const QString parent = dir.absolutePath();
        if (!m_watcher.directories().contains(parent)) {
            m_watcher.addPath(parent);
        }
    }
}

void NoteStore::refreshTheme()
{
    QVariantMap next;
    if (m_themeChoice == QStringLiteral("dmon")) {
        QFile file(m_tokenFile);
        if (file.open(QIODevice::ReadOnly)) {
            next = QJsonDocument::fromJson(file.read(128 * 1024)).toVariant().toMap();
        }
    } else {
        for (const QVariant &tv : m_bundledThemes) {
            const QVariantMap t = tv.toMap();
            if (t.value(QStringLiteral("id")).toString() == m_themeChoice) {
                next = t;
                break;
            }
        }
    }
    if (next.isEmpty() && !m_bundledThemes.isEmpty()) {
        next = m_bundledThemes.constFirst().toMap();
    }
    if (next != m_activeTheme) {
        m_activeTheme = next;
        emit themeChanged();
    }
}

void NoteStore::setThemeChoice(const QString &choice)
{
    const QString clean = choice.trimmed().isEmpty() ? QStringLiteral("dmon") : choice.trimmed();
    if (m_themeChoice != clean) {
        m_themeChoice = clean;
        savePreferences();
        refreshTheme();
        emit themeChanged();
    }
}

void NoteStore::setSyncEnabled(bool enabled)
{
    if (m_syncEnabled != enabled) {
        m_syncEnabled = enabled;
        savePreferences();
        emit syncToggleRequested(m_syncEnabled, m_syncPort);
        emit syncChanged();
    }
}

void NoteStore::setSyncPort(int port)
{
    const int clamped = qBound(1024, port, 65535);
    if (m_syncPort != clamped) {
        m_syncPort = clamped;
        savePreferences();
        if (m_syncEnabled) {
            emit syncToggleRequested(true, m_syncPort);
        }
        emit syncChanged();
    }
}

void NoteStore::regenerateSyncPin()
{
    m_syncPin = QString::number(100000 + QRandomGenerator::global()->bounded(900000));
    savePreferences();
    emit syncChanged();
}

void NoteStore::setSyncStatus(const QString &status)
{
    if (m_syncStatus != status) {
        m_syncStatus = status;
        emit syncChanged();
    }
}

void NoteStore::setConnectedPeers(const QVariantList &peers)
{
    m_connectedPeers = peers;
    emit syncChanged();
}

void NoteStore::requestFullResync()
{
    emit fullResyncRequested();
}

void NoteStore::loadPreferences()
{
    QFile f(m_prefsPath);
    if (!f.open(QIODevice::ReadOnly)) {
        return;
    }
    const QJsonObject obj = QJsonDocument::fromJson(f.readAll()).object();
    m_deviceId = obj.value(QStringLiteral("deviceId")).toString();
    m_themeChoice = obj.value(QStringLiteral("themeChoice")).toString(QStringLiteral("dmon"));
    m_syncEnabled = obj.value(QStringLiteral("syncEnabled")).toBool(true);
    m_syncPort = obj.value(QStringLiteral("syncPort")).toInt(47821);
    m_syncPin = obj.value(QStringLiteral("syncPin")).toString();
}

void NoteStore::savePreferences() const
{
    QDir().mkpath(QFileInfo(m_prefsPath).absolutePath());
    QJsonObject obj;
    obj.insert(QStringLiteral("deviceId"), m_deviceId);
    obj.insert(QStringLiteral("themeChoice"), m_themeChoice);
    obj.insert(QStringLiteral("syncEnabled"), m_syncEnabled);
    obj.insert(QStringLiteral("syncPort"), m_syncPort);
    obj.insert(QStringLiteral("syncPin"), m_syncPin);
    QSaveFile f(m_prefsPath);
    if (f.open(QIODevice::WriteOnly | QIODevice::Truncate)) {
        f.write(QJsonDocument(obj).toJson(QJsonDocument::Indented));
        f.commit();
    }
}

void NoteStore::requestPopout(const QString &noteId) { emit popoutRequested(noteId); }
void NoteStore::reloadFromDisk() { load(true); }
