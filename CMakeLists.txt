cmake_minimum_required(VERSION 3.24)
project(DmonNotes VERSION 0.1.0 LANGUAGES CXX)
include(GNUInstallDirs)

find_package(Qt6 6.7 REQUIRED COMPONENTS Core Gui DBus Qml Quick QuickControls2 Widgets Network)
qt_standard_project_setup(REQUIRES 6.7)

add_executable(dmon-notes
    desktop/main.cpp
    core/notestore.cpp
    core/syncserver.cpp
    cli/cli.cpp
)

qt_add_resources(dmon-notes interface PREFIX / FILES
    desktop/Main.qml
    desktop/DmonButton.qml
    desktop/DmonIcon.qml
    desktop/DmonLogo.qml
    desktop/DmonField.qml
    desktop/DmonSwitch.qml
    desktop/MiniCalendar.qml
    desktop/StickyCard.qml
    desktop/NoteEditorDialog.qml
    desktop/PopoutNote.qml
    branding/dmon-notes.svg
    branding/fonts/JetBrainsMono-Regular.ttf
    branding/fonts/JetBrainsMono-Medium.ttf
    branding/fonts/JetBrainsMono-SemiBold.ttf
    branding/fonts/JetBrainsMono-Bold.ttf
    branding/themes/amoled.json
    branding/themes/aurora.json
    branding/themes/carbon.json
    branding/themes/clay.json
    branding/themes/cyberpunk.json
    branding/themes/dune.json
    branding/themes/dusk.json
    branding/themes/ember.json
    branding/themes/frost.json
    branding/themes/minimal.json
    branding/themes/mono.json
    branding/themes/void.json
)

target_compile_features(dmon-notes PRIVATE cxx_std_20)
target_include_directories(dmon-notes PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_link_libraries(dmon-notes PRIVATE
    Qt6::Core
    Qt6::Gui
    Qt6::DBus
    Qt6::Quick
    Qt6::QuickControls2
    Qt6::Widgets
    Qt6::Network
)

install(TARGETS dmon-notes RUNTIME DESTINATION ${CMAKE_INSTALL_BINDIR})
install(PROGRAMS cli/dmon-notes-cli DESTINATION ${CMAKE_INSTALL_BINDIR})
install(FILES integrations/org.dmon.Notes.desktop DESTINATION ${CMAKE_INSTALL_DATADIR}/applications)
install(FILES branding/dmon-notes.svg DESTINATION ${CMAKE_INSTALL_DATADIR}/icons/hicolor/scalable/apps)
install(FILES LICENSE DESTINATION ${CMAKE_INSTALL_DATADIR}/licenses/dmon-notes)
