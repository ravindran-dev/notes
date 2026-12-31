// SPDX-License-Identifier: MIT
#pragma once

#include <QFileSystemWatcher>
#include <QJsonObject>
#include <QObject>
#include <QVariantList>
#include <QVariantMap>

class NoteStore : public QObject
{
    Q_OBJECT
    Q_PROPERTY(QVariantList notes READ notes NOTIFY notesChanged)
    Q_PROPERTY(QStringList headings READ headings NOTIFY headingsChanged)
    Q_PROPERTY(QVariantMap dateCounts READ dateCounts NOTIFY notesChanged)
    Q_PROPERTY(QVariantMap theme READ theme NOTIFY themeChanged)
    Q_PROPERTY(QString themeChoice READ themeChoice NOTIFY themeChanged)
    Q_PROPERTY(QVariantList availableThemes READ availableThemes CONSTANT)
    Q_PROPERTY(QString todayDate READ todayDate NOTIFY todayChanged)
    Q_PROPERTY(QString dataPath READ dataPath CONSTANT)
    Q_PROPERTY(QString deviceId READ deviceId CONSTANT)
    Q_PROPERTY(QString deviceName READ deviceName CONSTANT)
    Q_PROPERTY(bool syncEnabled READ syncEnabled WRITE setSyncEnabled NOTIFY syncChanged)
    Q_PROPERTY(int syncPort READ syncPort WRITE setSyncPort NOTIFY syncChanged)
    Q_PROPERTY(QString syncPin READ syncPin NOTIFY syncChanged)
    Q_PROPERTY(QStringList localAddresses READ localAddresses NOTIFY syncChanged)
    Q_PROPERTY(QString syncStatus READ syncStatus NOTIFY syncChanged)
    Q_PROPERTY(bool duplexConnected READ duplexConnected NOTIFY syncChanged)
    Q_PROPERTY(QVariantList connectedPeers READ connectedPeers NOTIFY syncChanged)
    Q_PROPERTY(int conflictCount READ conflictCount NOTIFY notesChanged)

public:
    explicit NoteStore(const QString &customDataPath = QString(), QObject *parent = nullptr);

    QVariantList notes() const;
    QStringList headings() const;
    QVariantMap dateCounts() const;
    QVariantMap theme() const;
    QString themeChoice() const;
    QVariantList availableThemes() const;
    QString todayDate() const;
    QString dataPath() const;
    QString deviceId() const;
    QString deviceName() const;
    bool syncEnabled() const;
    int syncPort() const;
    QString syncPin() const;
    QStringList localAddresses() const;
    QString syncStatus() const;
    bool duplexConnected() const;
    QVariantList connectedPeers() const;
    int conflictCount() const;

    Q_INVOKABLE QString addNote(const QString &date,
                                const QString &heading,
                                const QString &title,
                                const QString &body,
                                const QString &color = QStringLiteral("default"),
                                const QVariantList &checklist = QVariantList());
    Q_INVOKABLE QString quickCapture(const QString &date,
                                     const QString &defaultHeading,
                                     const QString &rawText);
    Q_INVOKABLE bool updateNote(const QString &id, const QVariantMap &fields);
    Q_INVOKABLE QVariantMap deleteNote(const QString &id);
    Q_INVOKABLE bool restoreNote(const QVariantMap &noteSnapshot);
    Q_INVOKABLE QString duplicateNote(const QString &id);
    Q_INVOKABLE bool moveNote(const QString &id, const QString &newDate, const QString &newHeading);
    Q_INVOKABLE bool togglePin(const QString &id);
    Q_INVOKABLE bool toggleArchive(const QString &id);
    Q_INVOKABLE bool setColor(const QString &id, const QString &color);
    Q_INVOKABLE bool addCheckItem(const QString &noteId, const QString &text);
    Q_INVOKABLE bool toggleCheckItem(const QString &noteId, const QString &itemId);
    Q_INVOKABLE bool updateCheckItemText(const QString &noteId, const QString &itemId, const QString &text);
    Q_INVOKABLE bool removeCheckItem(const QString &noteId, const QString &itemId);
    Q_INVOKABLE bool resolveConflictRestore(const QString &noteId, const QString &conflictId);
    Q_INVOKABLE bool resolveConflictDismiss(const QString &noteId, const QString &conflictId);
    Q_INVOKABLE bool resolveConflictSplit(const QString &noteId, const QString &conflictId);
    Q_INVOKABLE QVariantMap noteById(const QString &id) const;

    Q_INVOKABLE bool addHeading(const QString &name);
    Q_INVOKABLE bool renameHeading(const QString &oldName, const QString &newName);
    Q_INVOKABLE bool deleteHeading(const QString &name, const QString &reassignTo = QStringLiteral("General"));

    Q_INVOKABLE bool exportJson(const QString &filePathOrUrl) const;
    Q_INVOKABLE QVariantMap importJson(const QString &filePathOrUrl);
    Q_INVOKABLE bool exportMarkdown(const QString &filePathOrUrl,
                                    const QString &dateFilter = QString(),
                                    const QString &headingFilter = QString()) const;
    Q_INVOKABLE void copyText(const QString &text) const;
    Q_INVOKABLE QString formatNotePlain(const QString &id) const;

    Q_INVOKABLE void setThemeChoice(const QString &choice);
    Q_INVOKABLE void setSyncEnabled(bool enabled);
    Q_INVOKABLE void setSyncPort(int port);
    Q_INVOKABLE void regenerateSyncPin();
    Q_INVOKABLE void setSyncStatus(const QString &status);
    Q_INVOKABLE void setConnectedPeers(const QVariantList &peers);
    Q_INVOKABLE void requestFullResync();

    QJsonObject toJsonObject() const;
    QVariantMap mergePayload(const QJsonObject &incoming, bool broadcastDelta = false);
    QVariantMap mergeSingleNote(const QJsonObject &incomingNote, bool fromRemote = true);
    bool applyRemoteDelete(const QString &id, qint64 deletedAt, const QString &deletedBy, qint64 deletedRev = 0);

    Q_INVOKABLE void requestPopout(const QString &noteId);
    Q_INVOKABLE void reloadFromDisk();

signals:
    void notesChanged();
    void headingsChanged();
    void themeChanged();
    void todayChanged();
    void syncChanged();
    void popoutRequested(const QString &noteId);
    void toastRequested(const QString &message, bool isError);
    void syncToggleRequested(bool enabled, int port);
    void fullResyncRequested();
    // Emitted ONLY on local mutations (or Dmon Tools file reload) so SyncServer pushes live!
    void localNoteUpserted(const QJsonObject &note);
    void localNoteDeleted(const QString &id, qint64 deletedAt, const QString &deletedBy, qint64 deletedRev);
    void localHeadingsChanged(const QStringList &headings);

private:
    struct Tombstone {
        qint64 at = 0;
        qint64 rev = 0;
        QString by;
    };

    void load(bool fromExternalChange = false);
    void save(bool createBackup = false);
    void backupFile() const;
    void seedDefaults();
    void loadBundledThemes();
    void watchThemeFiles();
    void refreshTheme();
    void loadPreferences();
    void savePreferences() const;
    bool mergeNoteMaps(QVariantMap &target, const QVariantMap &incoming, bool &createdConflict);
    static QVariantList mergeChecklists(const QVariantList &localList, const QVariantList &remoteList);
    static QString contentHash(const QVariantMap &note);
    static QString normalizeDate(const QString &date);
    static QString normalizePath(const QString &pathOrUrl);
    static QString newUuid();
    static qint64 nowMs();
    static QVariantList sortNotes(QVariantList list);
    static bool headingEquals(const QString &a, const QString &b);

    QString m_dataPath;
    QString m_prefsPath;
    QString m_backupDir;
    QString m_tokenFile;
    QString m_deviceId;
    QString m_deviceName;

    QVariantList m_notes;
    QStringList m_headings;
    QMap<QString, Tombstone> m_tombstones;
    qint64 m_storeUpdatedAt = 0;

    QVariantList m_bundledThemes;
    QVariantMap m_activeTheme;
    QString m_themeChoice = QStringLiteral("dmon");
    QFileSystemWatcher m_watcher;
    bool m_ignoreNextFileChange = false;

    bool m_syncEnabled = true;
    int m_syncPort = 47821;
    QString m_syncPin;
    QString m_syncStatus = QStringLiteral("Off");
    QVariantList m_connectedPeers;
};
