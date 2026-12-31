// SPDX-License-Identifier: MIT
#include "cli/cli.h"
#include "core/notestore.h"
#include "core/syncserver.h"

#include <QApplication>
#include <QCommandLineParser>
#include <QDBusConnection>
#include <QDBusInterface>
#include <QDBusReply>
#include <QFontDatabase>
#include <QIcon>
#include <QMenu>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QQuickStyle>
#include <QSystemTrayIcon>
#include <QWindow>

class AppBridge : public QObject
{
    Q_OBJECT
    Q_CLASSINFO("D-Bus Interface", "org.dmon.Notes")

public:
    explicit AppBridge(QWindow *window, NoteStore *store, QObject *parent = nullptr)
        : QObject(parent)
        , m_window(window)
        , m_store(store)
    {}

public slots:
    Q_SCRIPTABLE void showWindow()
    {
        if (m_window) {
            m_window->show();
            m_window->raise();
            m_window->requestActivate();
        }
    }
    Q_SCRIPTABLE void quickNote()
    {
        showWindow();
        emit quickFocusRequested();
    }
    Q_SCRIPTABLE void reloadNotes()
    {
        m_store->reloadFromDisk();
    }

signals:
    void quickFocusRequested();

private:
    QWindow *m_window;
    NoteStore *m_store;
};

int main(int argc, char **argv)
{
    if (argc > 1 && QByteArray(argv[1]) == "--cli") {
        QCoreApplication app(argc, argv);
        auto args = app.arguments().mid(2);
        if (args.isEmpty()) {
            args.append(QStringLiteral("--help"));
        }
        return runCli(args);
    }

    QApplication app(argc, argv);
    app.setOrganizationName(QStringLiteral("Dmon"));
    app.setOrganizationDomain(QStringLiteral("dmon.local"));
    app.setApplicationName(QStringLiteral("Dmon Notes"));
    app.setApplicationVersion(QStringLiteral("0.1.0"));
    app.setDesktopFileName(QStringLiteral("org.dmon.Notes"));

    // Load bundled JetBrains Mono weights for pixel-consistent Dmon typography
    for (const char *weight : {"Regular", "Medium", "SemiBold", "Bold"}) {
        QFontDatabase::addApplicationFont(QStringLiteral(":/branding/fonts/JetBrainsMono-%1.ttf").arg(QLatin1String(weight)));
    }

    QCommandLineParser parser;
    const QCommandLineOption quickOption(QStringLiteral("quick"), QStringLiteral("Focus quick note capture on launch."));
    const QCommandLineOption dateOption(QStringLiteral("date"), QStringLiteral("Open a specific date (YYYY-MM-DD)."), QStringLiteral("date"));
    parser.addOption(quickOption);
    parser.addOption(dateOption);
    parser.addHelpOption();
    parser.process(app);

    const QString service = QStringLiteral("org.dmon.Notes");
    auto bus = QDBusConnection::sessionBus();
    {
        QDBusInterface running(service, QStringLiteral("/App"), service, bus);
        if (running.isValid()) {
            const QString method = parser.isSet(quickOption) ? QStringLiteral("quickNote") : QStringLiteral("showWindow");
            if (QDBusReply<void>(running.call(method)).isValid()) {
                return 0;
            }
        }
    }

    const QIcon icon(QStringLiteral(":/branding/dmon-notes.svg"));
    app.setWindowIcon(icon);
    QQuickStyle::setStyle(QStringLiteral("Basic"));

    NoteStore store;
    SyncServer syncServer(&store);
    QObject::connect(&store, &NoteStore::syncToggleRequested, &syncServer, [&syncServer](bool enabled, int port) {
        if (enabled) {
            syncServer.start(port);
        } else {
            syncServer.stop();
        }
    });
    if (store.syncEnabled()) {
        syncServer.start(store.syncPort());
    }

    QQmlApplicationEngine engine;
    engine.rootContext()->setContextProperty(QStringLiteral("store"), &store);
    engine.rootContext()->setContextProperty(QStringLiteral("startQuick"), parser.isSet(quickOption));
    engine.rootContext()->setContextProperty(QStringLiteral("startDate"), parser.value(dateOption));
    engine.load(QUrl(QStringLiteral("qrc:/desktop/Main.qml")));
    if (engine.rootObjects().isEmpty()) {
        return 1;
    }

    auto *window = qobject_cast<QWindow *>(engine.rootObjects().constFirst());
    AppBridge bridge(window, &store);
    bus.registerObject(QStringLiteral("/App"), &bridge, QDBusConnection::ExportScriptableSlots);
    bus.registerService(service);
    engine.rootContext()->setContextProperty(QStringLiteral("appBridge"), &bridge);

    QSystemTrayIcon tray(icon);
    QMenu menu;
    if (window && QSystemTrayIcon::isSystemTrayAvailable()) {
        auto *openAct = menu.addAction(QStringLiteral("Open Dmon Notes"));
        QObject::connect(openAct, &QAction::triggered, &bridge, &AppBridge::showWindow);
        auto *quickAct = menu.addAction(QStringLiteral("Quick Note"));
        QObject::connect(quickAct, &QAction::triggered, &bridge, &AppBridge::quickNote);
        menu.addSeparator();
        auto *syncAct = menu.addAction(QStringLiteral("Sync: %1").arg(store.syncStatus()));
        syncAct->setEnabled(false);
        QObject::connect(&store, &NoteStore::syncChanged, syncAct, [syncAct, &store] {
            syncAct->setText(QStringLiteral("Sync: %1").arg(store.syncStatus()));
        });
        menu.addSeparator();
        menu.addAction(QStringLiteral("Quit"), &app, &QApplication::quit);
        tray.setContextMenu(&menu);
        tray.setToolTip(QStringLiteral("Dmon Notes"));
        QObject::connect(&tray, &QSystemTrayIcon::activated, openAct, [openAct](QSystemTrayIcon::ActivationReason reason) {
            if (reason == QSystemTrayIcon::Trigger) {
                openAct->trigger();
            }
        });
        tray.show();
    }

    return app.exec();
}

#include "main.moc"
