#!/usr/bin/env python3
"""Dov Scratchpad desktop client: the web UI in a QtWebEngine window with a tray icon.

Usage: dov-scratchpad-desktop.py [--url URL] [--hidden] [--toggle]
URL: --url, else $DOV_SCRATCHPAD_URL, else the value saved in ~/.config/dov-scratchpad-desktop/url,
else https://dovgro.duckdns.org/scratchpad/. Running it again raises the running window
(--toggle shows/hides it instead, handy for a panel launcher or a keyboard shortcut).
"""
import argparse
import os
import sys
from pathlib import Path

from PySide6.QtCore import QByteArray, QSettings, QTimer, QUrl, Qt
from PySide6.QtGui import QAction, QDesktopServices, QIcon, QKeySequence, QShortcut
from PySide6.QtNetwork import QLocalServer, QLocalSocket
from PySide6.QtWebEngineCore import QWebEnginePage, QWebEngineProfile, QWebEngineSettings
from PySide6.QtWebEngineWidgets import QWebEngineView
from PySide6.QtWidgets import QApplication, QMainWindow, QMenu, QSystemTrayIcon

APP = "dov-scratchpad-desktop"
DEFAULT_URL = "https://dovgro.duckdns.org/scratchpad/"
HERE = Path(__file__).resolve().parent
ICON = HERE.parent / "web-app" / "static" / "icon.svg"
CONF = Path(os.environ.get("XDG_CONFIG_HOME", Path.home() / ".config")) / APP
DATA = Path(os.environ.get("XDG_DATA_HOME", Path.home() / ".local/share")) / APP


def resolve_url(arg):
    if arg:
        return arg
    if os.environ.get("DOV_SCRATCHPAD_URL"):
        return os.environ["DOV_SCRATCHPAD_URL"]
    f = CONF / "url"
    if f.exists() and f.read_text().strip():
        return f.read_text().strip()
    return DEFAULT_URL


class _LinkOpener(QWebEnginePage):
    """Throwaway page for popups: whatever it is asked to load goes to the default browser."""
    def acceptNavigationRequest(self, url, nav_type, is_main):
        if url.scheme() in ("http", "https", "mailto"):
            QDesktopServices.openUrl(url)
        QTimer.singleShot(0, self.view_.deleteLater)
        return False


class Page(QWebEnginePage):
    def __init__(self, profile, origin, parent=None):
        super().__init__(profile, parent)
        self.origin = origin
        # Microphone / camera / clipboard for our own origin only.
        self.permissionRequested.connect(self.on_permission)

    def on_permission(self, perm):
        if perm.origin().host() == self.origin.host():
            perm.grant()
        else:
            perm.deny()

    def createWindow(self, _type):   # target=_blank etc: open in the default browser
        # A page only starts loading once it is attached to a view, so give it a hidden one.
        view = QWebEngineView()
        helper = _LinkOpener(self.profile(), view)
        view.setPage(helper)
        helper.view_ = view
        return helper

    def acceptNavigationRequest(self, url, nav_type, is_main):
        if is_main and url.scheme() in ("http", "https", "mailto") and url.host() != self.origin.host():
            QDesktopServices.openUrl(url)
            return False
        return super().acceptNavigationRequest(url, nav_type, is_main)

    def javaScriptConsoleMessage(self, *a):
        pass


class Window(QMainWindow):
    def __init__(self, url):
        super().__init__()
        self.setWindowTitle("Dov Scratchpad")
        self.icon = QIcon(str(ICON)) if ICON.exists() else QIcon.fromTheme("accessories-text-editor")
        self.setWindowIcon(self.icon)
        self.quitting = False
        self.settings = QSettings(str(CONF / "window.ini"), QSettings.IniFormat)

        DATA.mkdir(parents=True, exist_ok=True)
        self.profile = QWebEngineProfile(APP, self)           # named => persistent cookies/localStorage
        self.profile.setPersistentStoragePath(str(DATA / "storage"))
        self.profile.setCachePath(str(DATA / "cache"))
        self.profile.setPersistentCookiesPolicy(QWebEngineProfile.ForcePersistentCookies)
        self.profile.settings().setAttribute(QWebEngineSettings.ScreenCaptureEnabled, True)
        self.profile.settings().setAttribute(QWebEngineSettings.JavascriptCanAccessClipboard, True)
        self.profile.settings().setAttribute(QWebEngineSettings.JavascriptCanPaste, True)
        self.profile.settings().setAttribute(QWebEngineSettings.PlaybackRequiresUserGesture, False)

        self.url = QUrl(url)
        self.view = QWebEngineView(self)
        self.view.setPage(Page(self.profile, self.url, self.view))
        self.setCentralWidget(self.view)
        self.view.load(self.url)

        geo = self.settings.value("geometry")
        if isinstance(geo, QByteArray):
            self.restoreGeometry(geo)
        else:
            self.resize(480, 760)

        QShortcut(QKeySequence("F5"), self, self.view.reload)
        QShortcut(QKeySequence("Ctrl+R"), self, self.view.reload)
        QShortcut(QKeySequence("Ctrl+Q"), self, self.quit)
        QShortcut(QKeySequence("Ctrl+W"), self, self.hide)
        QShortcut(QKeySequence("Escape"), self, self.hide)
        QShortcut(QKeySequence("Ctrl++"), self, lambda: self.zoom(0.1))
        QShortcut(QKeySequence("Ctrl+="), self, lambda: self.zoom(0.1))
        QShortcut(QKeySequence("Ctrl+-"), self, lambda: self.zoom(-0.1))
        QShortcut(QKeySequence("Ctrl+0"), self, lambda: self.view.setZoomFactor(1.0))
        self.view.setZoomFactor(float(self.settings.value("zoom", 1.0)))

        self.tray = QSystemTrayIcon(self.icon, self)
        self.tray.setToolTip("Dov Scratchpad")
        menu = QMenu()
        for text, fn in (("Show / hide", self.toggle), ("Hide decrypted messages", self.hide_decrypted), ("Reload", self.view.reload), ("Quit", self.quit)):
            a = QAction(text, menu)
            a.triggered.connect(fn)
            menu.addAction(a)
        self.menu = menu
        self.tray.setContextMenu(menu)
        self.tray.activated.connect(lambda r: self.toggle() if r in (QSystemTrayIcon.Trigger, QSystemTrayIcon.MiddleClick) else None)
        self.tray.show()

    def hide_decrypted(self):   # same as Ctrl+Shift+L in the page
        self.view.page().runJavaScript("if (typeof hideAll === 'function') hideAll();")

    def zoom(self, d):
        self.view.setZoomFactor(max(0.5, min(3.0, self.view.zoomFactor() + d)))

    def raise_window(self):
        self.show()
        self.setWindowState(self.windowState() & ~Qt.WindowMinimized)
        self.raise_()
        self.activateWindow()

    def toggle(self):
        if self.isVisible() and self.isActiveWindow():
            self.hide()
        else:
            self.raise_window()

    def save(self):
        self.settings.setValue("geometry", self.saveGeometry())
        self.settings.setValue("zoom", self.view.zoomFactor())
        self.settings.sync()

    def closeEvent(self, e):
        self.save()
        if self.quitting or not self.tray.isVisible():
            e.accept()
        else:
            e.ignore()      # close-to-tray
            self.hide()

    def quit(self):
        self.quitting = True
        self.save()
        QApplication.quit()


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--url")
    ap.add_argument("--hidden", action="store_true", help="start in the tray only")
    ap.add_argument("--toggle", action="store_true", help="show/hide the running instance")
    args = ap.parse_args()

    # Single instance: hand over to the running one if there is one.
    sock = QLocalSocket()
    name = f"{APP}-{os.getuid()}"
    sock.connectToServer(name)
    if sock.waitForConnected(300):
        sock.write(b"toggle" if args.toggle else b"show")
        sock.waitForBytesWritten(1000)
        return 0

    CONF.mkdir(parents=True, exist_ok=True)
    app = QApplication(sys.argv[:1])
    app.setApplicationName(APP)
    app.setDesktopFileName(APP)
    app.setQuitOnLastWindowClosed(False)
    win = Window(resolve_url(args.url))

    QLocalServer.removeServer(name)
    server = QLocalServer()
    server.listen(name)

    def on_conn():
        c = server.nextPendingConnection()
        def read():
            msg = bytes(c.readAll()).decode()
            win.toggle() if msg == "toggle" else win.raise_window()
        c.readyRead.connect(read)
    server.newConnection.connect(on_conn)

    if not args.hidden:
        win.raise_window()
    return app.exec()


if __name__ == "__main__":
    sys.exit(main())
