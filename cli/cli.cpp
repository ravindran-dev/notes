// SPDX-License-Identifier: MIT
#include "cli/cli.h"
#include "core/notestore.h"

#include <QDate>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QTextStream>

int runCli(const QStringList &args)
{
    QTextStream out(stdout);
    QTextStream err(stderr);
    if (args.isEmpty() || args.first() == QStringLiteral("--help") || args.first() == QStringLiteral("-h")) {
        out << "Usage: dmon-notes-cli <command> [options]\n\n"
            << "Commands:\n"
            << "  today [--json]                        List today's notes\n"
            << "  list [--date D] [--heading H] [--json]\n"
            << "  add [--date D] [--heading H] [--title T] <text>\n"
            << "  headings [--json]                     List all headings\n"
            << "  export <file.json|file.md>            Export notes\n"
            << "  status [--json]                       Show store and live sync status\n";
        return 0;
    }

    const QString cmd = args.first();
    const bool json = args.contains(QStringLiteral("--json"));
    NoteStore store;

    auto optValue = [&args](const QString &name) -> QString {
        const int idx = args.indexOf(name);
        if (idx >= 0 && idx + 1 < args.size()) {
            return args.at(idx + 1);
        }
        return QString();
    };

    if (cmd == QStringLiteral("headings")) {
        if (json) {
            out << QJsonDocument(QJsonArray::fromStringList(store.headings())).toJson(QJsonDocument::Compact) << '\n';
        } else {
            for (const QString &h : store.headings()) {
                out << h << '\n';
            }
        }
        return 0;
    }

    if (cmd == QStringLiteral("today") || cmd == QStringLiteral("list")) {
        const QString dateFilter = cmd == QStringLiteral("today") ? store.todayDate() : optValue(QStringLiteral("--date"));
        const QString headingFilter = optValue(QStringLiteral("--heading"));
        QJsonArray arr;
        for (const QVariant &v : store.notes()) {
            const QVariantMap n = v.toMap();
            if (n.value(QStringLiteral("archived")).toBool()) {
                continue;
            }
            if (!dateFilter.isEmpty() && n.value(QStringLiteral("date")).toString() != dateFilter) {
                continue;
            }
            if (!headingFilter.isEmpty() && n.value(QStringLiteral("heading")).toString().compare(headingFilter, Qt::CaseInsensitive) != 0) {
                continue;
            }
            arr.append(QJsonObject::fromVariantMap(n));
        }
        if (json) {
            out << QJsonDocument(arr).toJson(QJsonDocument::Compact) << '\n';
        } else {
            if (arr.isEmpty()) {
                out << "No notes found.\n";
                return 0;
            }
            for (const QJsonValue &val : arr) {
                const QJsonObject n = val.toObject();
                const QString title = n.value(QStringLiteral("title")).toString();
                const QString body = n.value(QStringLiteral("body")).toString().trimmed();
                out << (n.value(QStringLiteral("pinned")).toBool() ? "* " : "- ")
                    << "[" << n.value(QStringLiteral("date")).toString() << " · #"
                    << n.value(QStringLiteral("heading")).toString() << "] "
                    << (title.isEmpty() ? body.left(60) : title) << '\n';
            }
        }
        return 0;
    }

    if (cmd == QStringLiteral("add")) {
        QString date = optValue(QStringLiteral("--date"));
        if (date.isEmpty()) {
            date = store.todayDate();
        }
        const QString heading = optValue(QStringLiteral("--heading"));
        const QString title = optValue(QStringLiteral("--title"));
        QStringList textParts;
        for (int i = 1; i < args.size(); ++i) {
            const QString &a = args.at(i);
            if (a == QStringLiteral("--date") || a == QStringLiteral("--heading") || a == QStringLiteral("--title")) {
                ++i;
                continue;
            }
            if (a == QStringLiteral("--json")) {
                continue;
            }
            textParts.append(a);
        }
        const QString text = textParts.join(QLatin1Char(' ')).trimmed();
        if (text.isEmpty() && title.isEmpty()) {
            err << "Error: note text is required.\n";
            return 1;
        }
        const QString id = title.isEmpty()
            ? store.quickCapture(date, heading.isEmpty() ? QStringLiteral("General") : heading, text)
            : store.addNote(date, heading.isEmpty() ? QStringLiteral("General") : heading, title, text);
        if (json) {
            out << QJsonDocument(QJsonObject::fromVariantMap(store.noteById(id))).toJson(QJsonDocument::Compact) << '\n';
        } else {
            out << "Added note " << id << '\n';
        }
        return 0;
    }

    if (cmd == QStringLiteral("export")) {
        if (args.size() < 2) {
            err << "Error: destination path required.\n";
            return 1;
        }
        const QString target = args.at(1);
        const bool ok = target.endsWith(QStringLiteral(".md"), Qt::CaseInsensitive)
            ? store.exportMarkdown(target)
            : store.exportJson(target);
        if (!ok) {
            err << "Error: failed to export to " << target << '\n';
            return 1;
        }
        out << "Exported to " << target << '\n';
        return 0;
    }

    if (cmd == QStringLiteral("status")) {
        QJsonObject s;
        s.insert(QStringLiteral("dataPath"), store.dataPath());
        s.insert(QStringLiteral("noteCount"), store.notes().size());
        s.insert(QStringLiteral("headingCount"), store.headings().size());
        s.insert(QStringLiteral("todayCount"), store.dateCounts().value(store.todayDate()).toInt());
        s.insert(QStringLiteral("syncEnabled"), store.syncEnabled());
        s.insert(QStringLiteral("syncPort"), store.syncPort());
        const QString statusFile = QFileInfo(store.dataPath()).dir().filePath(QStringLiteral("sync-status.json"));
        QFile f(statusFile);
        if (f.open(QIODevice::ReadOnly)) {
            s.insert(QStringLiteral("live"), QJsonDocument::fromJson(f.readAll()).object());
        }
        if (json) {
            out << QJsonDocument(s).toJson(QJsonDocument::Compact) << '\n';
        } else {
            out << "Notes: " << store.notes().size()
                << " (" << store.dateCounts().value(store.todayDate()).toInt() << " today)\n"
                << "Store: " << store.dataPath() << '\n';
        }
        return 0;
    }

    err << "Unknown command: " << cmd << '\n';
    return 1;
}
