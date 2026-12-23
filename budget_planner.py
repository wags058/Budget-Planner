"""Budget Planner — native Qt desktop application."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
import uuid
from decimal import Decimal, InvalidOperation
from pathlib import Path

from PySide6.QtCore import QByteArray, QPoint, Qt, QMimeData, QProcess, QRectF, QTimer
from PySide6.QtGui import QColor, QDrag, QFont, QFontMetrics, QIcon, QPainter, QPen, QPixmap
from PySide6.QtWidgets import (
    QApplication, QAbstractItemView, QCheckBox, QColorDialog, QComboBox, QFrame,
    QHBoxLayout, QHeaderView, QLabel, QLayout, QLineEdit, QMainWindow, QMessageBox,
    QPushButton, QScrollArea, QSizePolicy, QSpinBox, QSplitter, QTableWidget,
    QTableWidgetItem, QVBoxLayout, QWidget,
)

SOURCE_PATH = Path(__file__).resolve()
SOURCE_HASH = hashlib.sha256(SOURCE_PATH.read_bytes()).hexdigest()
DATA_PATH = SOURCE_PATH.with_name("budget-data.json")
ROW_MIME = "application/x-budget-planner-row"
GROUP_MIME = "application/x-budget-planner-group"
FONT_CHOICES = [
    "Segoe UI", "Arial", "Calibri", "Aptos", "Verdana", "Tahoma", "Georgia",
    "Times New Roman", "Consolas", "Baskerville Old Face", "Blackadder ITC",
    "Bookman Old Style", "Bradley Hand ITC", "Brush Script MT", "Comic Sans MS",
    "Cooper Black", "Curlz MT", "Edwardian Script ITC", "Gabriola", "Garamond",
    "Harrington", "Ink Free", "Kristen ITC", "Lucida Calligraphy",
    "Monotype Corsiva", "Old English Text MT", "Papyrus", "Pristina",
    "Segoe Print", "Segoe Script", "Viner Hand ITC", "Vivaldi",
]


def money(cents):
    return f"${cents / 100:,.2f}"


def parse_money(text):
    value = Decimal(text.strip().replace("$", "").replace(",", ""))
    if not value.is_finite() or value < 0 or value > Decimal("999999999.99"):
        raise ValueError("Enter a non-negative amount.")
    return int(value.quantize(Decimal("0.01")) * 100)


def new_row():
    return dict(id=uuid.uuid4().hex, name="", amountCents=0,
                method="", due="", color="#ffffff")


def fingerprint(raw):
    return hashlib.sha256(raw).hexdigest()


def total(group):
    return sum(row["amountCents"] for row in group["rows"])


def normalize_group_exclusions(data):
    for page in ("bills", "income"):
        for group in data["pages"][page]:
            group.setdefault("excludeFromTotal", group["name"].strip().casefold() == f"irregular {page}")
    return data


def included_groups(groups):
    return [group for group in groups if not group["excludeFromTotal"]]


def account_totals(groups):
    accounts = {}
    for group in groups:
        for row in group["rows"]:
            words = row.get("method", "").split()
            if words:
                account = words[0].casefold().capitalize()
                accounts[account] = accounts.get(account, 0) + row["amountCents"]
    return dict(sorted(accounts.items()))


def budget_icon():
    """Load the shared golden bread icon in native Windows sizes."""
    return QIcon(str(SOURCE_PATH.with_name("budget-planner.ico")))


def blank_data():
    return normalize_group_exclusions(dict(version=1, settings=dict(font="Segoe UI", fontSize=10), pages={
        page: [dict(id=uuid.uuid4().hex, name=f"{kind} {page}", rows=[])
               for kind in ("Regular", "Irregular")]
        for page in ("bills", "income")}))


class InsertionMarker(QFrame):
    def __init__(self, parent):
        super().__init__(parent)
        self.setAttribute(Qt.WidgetAttribute.WA_TransparentForMouseEvents)
        self.setStyleSheet("background-color:#0c846d;border:1px solid #c5ffe9;border-radius:3px;")
        self.hide()

    def show_at(self, y, inset=0):
        parent = self.parentWidget()
        top = max(0, min(int(y) - 3, parent.height() - 6))
        self.setGeometry(inset, top, max(1, parent.width() - 2 * inset), 6)
        self.show()
        self.raise_()


class DragHandle(QLabel):
    def __init__(self, mime_type, payload, title, parent=None):
        super().__init__("⠿", parent)
        self.mime_type = mime_type
        self.payload = payload
        self.title = title
        self.start = None
        self.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.setCursor(Qt.CursorShape.OpenHandCursor)
        self.setToolTip("Drag to reorder")
        self.setObjectName("dragHandle")

    def mousePressEvent(self, event):
        if event.button() == Qt.MouseButton.LeftButton:
            self.start = event.position().toPoint()

    def mouseMoveEvent(self, event):
        if self.start is None or not event.buttons() & Qt.MouseButton.LeftButton:
            return
        if (event.position().toPoint() - self.start).manhattanLength() < QApplication.startDragDistance():
            return
        self.start = None
        mime = QMimeData()
        mime.setData(self.mime_type, json.dumps(self.payload).encode())
        drag = QDrag(self)
        drag.setMimeData(mime)
        caption = self.title()
        font = QFont(self.font())
        font.setPointSize(QApplication.instance().font().pointSize())
        metrics = QFontMetrics(font)
        text = metrics.elidedText(caption, Qt.TextElideMode.ElideRight, 300)
        width = max(130, metrics.horizontalAdvance(text) + 34)
        height = max(36, metrics.height() + 16)
        preview = QPixmap(width, height)
        preview.fill(Qt.GlobalColor.transparent)
        painter = QPainter(preview)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        painter.setBrush(QColor("#187563"))
        painter.setPen(QPen(QColor("#d5f7e7"), 2))
        painter.drawRoundedRect(QRectF(1, 1, width - 2, height - 2), 7, 7)
        painter.setFont(font)
        painter.setPen(QColor("white"))
        painter.drawText(QRectF(12, 0, width - 20, height),
                         Qt.AlignmentFlag.AlignVCenter, text)
        painter.end()
        drag.setPixmap(preview)
        drag.setHotSpot(QPoint(14, height // 2))
        drag.exec(Qt.DropAction.MoveAction)


class EntryTable(QTableWidget):
    def __init__(self, window, group, card):
        super().__init__(card)
        self.window = window
        self.group = group
        self.card = card
        self.setAcceptDrops(True)
        self.viewport().setAcceptDrops(True)
        self.setDragDropMode(QAbstractItemView.DragDropMode.DropOnly)
        self.setDropIndicatorShown(False)
        self.setSelectionBehavior(QAbstractItemView.SelectionBehavior.SelectItems)
        self.setSelectionMode(QAbstractItemView.SelectionMode.SingleSelection)
        self.setEditTriggers(QAbstractItemView.EditTrigger.DoubleClicked |
                             QAbstractItemView.EditTrigger.SelectedClicked |
                             QAbstractItemView.EditTrigger.EditKeyPressed |
                             QAbstractItemView.EditTrigger.AnyKeyPressed)
        self.setShowGrid(True)
        self.verticalHeader().hide()
        self.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        self.is_income = window.page == "income"
        self.setVerticalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAsNeeded if self.is_income
                                        else Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        self.setSizePolicy(QSizePolicy.Policy.Expanding, QSizePolicy.Policy.Expanding if self.is_income
                           else QSizePolicy.Policy.Fixed)
        self.columns = ["", "Name", "Amount", "Method", "Due", "Color", ""]
        self.fields = {1: "name", 2: "amountCents", 3: "method", 4: "due"}
        if self.is_income:
            self.columns = ["", "Source", "Amount", "Received", "Color", ""]
            self.fields = {1: "name", 2: "amountCents", 3: "due"}
        self.setColumnCount(len(self.columns))
        self.setHorizontalHeaderLabels(self.columns)
        header = self.horizontalHeader()
        header.setSectionResizeMode(QHeaderView.ResizeMode.Stretch)
        for column, width in ((0, 34), (2, 115), (len(self.columns)-2, 66), (len(self.columns)-1, 42)):
            header.setSectionResizeMode(column, QHeaderView.ResizeMode.Fixed)
            self.setColumnWidth(column, width)
        header.setSectionResizeMode(1, QHeaderView.ResizeMode.Stretch)
        header.setStretchLastSection(False)
        self.populate()
        self.insertion_marker = InsertionMarker(self.viewport())
        self.update_metrics()
        self.itemChanged.connect(self.edit_item)

    def populate(self):
        self.setRowCount(len(self.group["rows"]))
        for index, row in enumerate(self.group["rows"]):
            self.setCellWidget(index, 0, DragHandle(ROW_MIME, {
                "group": self.group["id"], "row": row["id"]},
                lambda r=row: f"{r['name'] or 'New entry'}  {money(r['amountCents'])}"))
            for col, field in self.fields.items():
                value = row.get(field)
                if field == "amountCents":
                    value = "" if value is None else money(value)
                item = QTableWidgetItem(str(value or "") if value != 0 else "0")
                if field == "amountCents":
                    item.setTextAlignment(Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter)
                self.setItem(index, col, item)
            swatch = QPushButton("●")
            swatch.setToolTip("Choose a row color")
            swatch.setCursor(Qt.CursorShape.PointingHandCursor)
            swatch.clicked.connect(lambda _, r=row, i=index: self.choose_color(r, i))
            self.setCellWidget(index, len(self.columns)-2, swatch)
            delete = QPushButton("×")
            delete.setObjectName("rowDelete")
            delete.setToolTip("Delete entry")
            delete.clicked.connect(lambda _, r=row: self.window.delete_row(self.group, r))
            self.setCellWidget(index, len(self.columns)-1, delete)
            self.paint_row(index)

    def update_metrics(self):
        metrics = QFontMetrics(self.font())
        row_height = max(38, metrics.height() + 17)
        header_height = max(34, QFontMetrics(self.horizontalHeader().font()).height() + 18)
        self.horizontalHeader().setFixedHeight(header_height)
        self.verticalHeader().setDefaultSectionSize(row_height)
        for index in range(self.rowCount()):
            self.setRowHeight(index, row_height)
        self.setColumnWidth(2, max(115, metrics.horizontalAdvance("$999,999.99") + 18))
        self.setColumnWidth(len(self.columns)-2, max(66, metrics.horizontalAdvance("Color") + 24))
        if self.is_income:
            visible_rows = max(2, min(self.rowCount(), 6))
            self.setMinimumHeight(header_height + visible_rows * row_height + 6)
        else:
            self.setFixedHeight(header_height + self.rowCount() * row_height + 6)

    def paint_row(self, index):
        row = self.group["rows"][index]
        color = QColor(row.get("color", "#ffffff"))
        if not color.isValid():
            color = QColor("white")
        luminance = 0.2126 * color.red() + 0.7152 * color.green() + 0.0722 * color.blue()
        background = color
        if luminance < 145:
            background = QColor(round(color.red() * 0.4 + 255 * 0.6),
                                round(color.green() * 0.4 + 255 * 0.6),
                                round(color.blue() * 0.4 + 255 * 0.6))
        for col in self.fields:
            item = self.item(index, col)
            item.setBackground(background)
            item.setForeground(QColor("#000000"))
        swatch = self.cellWidget(index, len(self.columns)-2)
        foreground = QColor("#172b38" if luminance > 145 else "#ffffff")
        swatch.setStyleSheet(f"background:{color.name()};color:{foreground.name()};"
                             "border:1px solid #b9c5ce;border-radius:5px;margin:5px;")

    def choose_color(self, row, index):
        color = QColorDialog.getColor(QColor(row.get("color", "#ffffff")), self, "Row color")
        if color.isValid():
            row["color"] = color.name()
            self.paint_row(index)
            self.window.changed()

    def edit_item(self, item):
        field = self.fields.get(item.column())
        if not field:
            return
        row = self.group["rows"][item.row()]
        old = row.get(field)
        new = item.text().strip()
        if field == "amountCents":
            try:
                new = parse_money(new)
            except (InvalidOperation, ValueError):
                QMessageBox.warning(self, "Invalid amount", "Please enter a valid non-negative dollar amount.")
                new = old
            self.blockSignals(True)
            item.setText("" if new is None else money(new))
            self.blockSignals(False)
        if new != old:
            row[field] = new
            self.window.changed()

    def insertion_index(self, y):
        index = self.rowAt(y)
        if index < 0:
            index = self.rowCount()
        elif y >= self.rowViewportPosition(index) + self.rowHeight(index) / 2:
            index += 1
        return index

    def show_row_insertion(self, index):
        if index < self.rowCount():
            y = self.rowViewportPosition(index)
        elif self.rowCount():
            last = self.rowCount() - 1
            y = self.rowViewportPosition(last) + self.rowHeight(last)
        else:
            y = 0
        self.insertion_marker.show_at(y)

    def dragEnterEvent(self, event):
        if event.mimeData().hasFormat(ROW_MIME) or event.mimeData().hasFormat(GROUP_MIME):
            self.dragMoveEvent(event)
        else:
            event.ignore()

    def dragMoveEvent(self, event):
        pos = event.position().toPoint()
        if event.mimeData().hasFormat(ROW_MIME):
            self.card.insertion_marker.hide()
            self.show_row_insertion(self.insertion_index(pos.y()))
            event.acceptProposedAction()
        elif event.mimeData().hasFormat(GROUP_MIME):
            self.insertion_marker.hide()
            self.card.show_group_insertion(self.viewport().mapTo(self.card, pos).y())
            event.acceptProposedAction()
        else:
            event.ignore()

    def dragLeaveEvent(self, event):
        self.insertion_marker.hide()
        self.card.insertion_marker.hide()
        event.accept()

    def dropEvent(self, event):
        self.insertion_marker.hide()
        self.card.insertion_marker.hide()
        mime = event.mimeData()
        pos = event.position().toPoint()
        target = self.group["id"]
        if mime.hasFormat(ROW_MIME):
            payload = json.loads(bytes(mime.data(ROW_MIME)))
            index = self.insertion_index(pos.y())
            event.acceptProposedAction()
            QTimer.singleShot(0, lambda: self.window.move_row(payload, target, index))
        elif mime.hasFormat(GROUP_MIME):
            payload = json.loads(bytes(mime.data(GROUP_MIME)))
            after = self.card.insert_after(self.viewport().mapTo(self.card, pos).y())
            event.acceptProposedAction()
            QTimer.singleShot(0, lambda: self.window.move_group(payload["group"], target, after))
        else:
            event.ignore()


class GroupCard(QFrame):
    def __init__(self, window, group):
        super().__init__()
        self.window = window
        self.group = group
        self.setObjectName("groupCard")
        self.setAcceptDrops(True)
        layout = QVBoxLayout(self)
        layout.setContentsMargins(14, 12, 14, 14)
        layout.setSpacing(9)
        top = QHBoxLayout()
        top.addWidget(DragHandle(GROUP_MIME, {"group": group["id"]}, lambda: group["name"]))
        name = QLineEdit(group["name"])
        name.setObjectName("groupName")
        name.setToolTip("Edit category name")
        name.editingFinished.connect(lambda: window.rename_group(group, name))
        top.addWidget(name, 1)
        self.subtotal = QLabel()
        self.subtotal.setObjectName("subtotal")
        top.addWidget(self.subtotal)
        exclude = QCheckBox(f"Exclude from Total {window.page.capitalize()}")
        exclude.setObjectName("excludeTotal")
        exclude.setChecked(group["excludeFromTotal"])
        exclude.toggled.connect(self.set_excluded)
        top.addWidget(exclude)
        add = QPushButton("+ Add entry")
        add.clicked.connect(lambda: window.add_row(group))
        top.addWidget(add)
        delete = QPushButton("Delete category")
        delete.setObjectName("danger")
        delete.clicked.connect(lambda: window.delete_group(group))
        top.addWidget(delete)
        layout.addLayout(top)
        self.insertion_marker = InsertionMarker(self)
        self.table = EntryTable(window, group, self)
        layout.addWidget(self.table, 1)
        if not group["rows"]:
            empty = QLabel("No entries yet. Add an entry or drag one here.")
            empty.setObjectName("muted")
            layout.addWidget(empty)
        self.refresh_total()

    def refresh_total(self):
        self.subtotal.setText(money(total(self.group)))

    def set_excluded(self, excluded):
        self.group["excludeFromTotal"] = excluded
        self.window.changed()

    def insert_after(self, y):
        return y > self.height() / 2

    def show_group_insertion(self, y):
        boundary = self.height() if self.insert_after(y) else 0
        self.insertion_marker.show_at(boundary, inset=8)

    def dragEnterEvent(self, event):
        if event.mimeData().hasFormat(GROUP_MIME) or event.mimeData().hasFormat(ROW_MIME):
            self.dragMoveEvent(event)
        else:
            event.ignore()

    def dragMoveEvent(self, event):
        if event.mimeData().hasFormat(GROUP_MIME):
            self.table.insertion_marker.hide()
            self.show_group_insertion(event.position().y())
            event.acceptProposedAction()
        elif event.mimeData().hasFormat(ROW_MIME):
            self.insertion_marker.hide()
            self.table.show_row_insertion(self.table.rowCount())
            event.acceptProposedAction()
        else:
            event.ignore()

    def dragLeaveEvent(self, event):
        self.insertion_marker.hide()
        self.table.insertion_marker.hide()
        event.accept()

    def dropEvent(self, event):
        self.insertion_marker.hide()
        self.table.insertion_marker.hide()
        mime = event.mimeData()
        target = self.group["id"]
        if mime.hasFormat(GROUP_MIME):
            payload = json.loads(bytes(mime.data(GROUP_MIME)))
            after = self.insert_after(event.position().y())
            event.acceptProposedAction()
            QTimer.singleShot(0, lambda: self.window.move_group(payload["group"], target, after))
        elif mime.hasFormat(ROW_MIME):
            payload = json.loads(bytes(mime.data(ROW_MIME)))
            event.acceptProposedAction()
            QTimer.singleShot(0, lambda: self.window.move_row(payload, target, len(self.group["rows"])))
        else:
            event.ignore()


class BudgetWindow(QMainWindow):
    def __init__(self, path=DATA_PATH, page="bills"):
        super().__init__()
        self.path = Path(path)
        self.saved_fingerprint = None
        self.dirty = False
        self.data = self.read_data()
        self.page = page
        self.cards = []
        self.income_splitter = None
        self.income_card_sizes = {}
        self.setWindowTitle("Budget Planner")
        self.setWindowIcon(budget_icon())
        self.resize(1380, 900)
        self.setMinimumSize(970, 620)
        self.build_ui()
        self.apply_font()
        self.render()
        self.timer = QTimer(self)
        self.timer.timeout.connect(self.check_external)
        self.timer.start(5000)

    def read_data(self):
        if not self.path.exists():
            return blank_data()
        raw = self.path.read_bytes()
        data = json.loads(raw)
        if data.get("version") != 1 or not all(k in data.get("pages", {}) for k in ("bills", "income")):
            raise ValueError("Unrecognized budget data format.")
        self.saved_fingerprint = fingerprint(raw)
        return normalize_group_exclusions(data)

    @property
    def groups(self):
        return self.data["pages"][self.page]

    def build_ui(self):
        root = QWidget()
        self.setCentralWidget(root)
        outer = QHBoxLayout(root)
        outer.setContentsMargins(0, 0, 0, 0)
        outer.setSpacing(0)
        sidebar = self.sidebar = QFrame()
        sidebar.setObjectName("sidebar")
        sidebar.setFixedWidth(232)
        nav = QVBoxLayout(sidebar)
        nav.setContentsMargins(20, 26, 20, 22)
        nav.setSpacing(10)
        title = self.brand = QLabel("Budget Planner")
        title.setObjectName("brand")
        nav.addWidget(title)
        sub = QLabel("PERSONAL FINANCES")
        sub.setObjectName("navLabel")
        nav.addWidget(sub)
        nav.addSpacing(20)
        self.nav_buttons = {}
        for page, label in (("bills", "Bills"), ("income", "Income")):
            button = QPushButton(label)
            button.setObjectName("navButton")
            button.setCheckable(True)
            button.clicked.connect(lambda _, p=page: self.switch_page(p))
            self.nav_buttons[page] = button
            nav.addWidget(button)
        nav.addStretch()
        label = QLabel("APPEARANCE")
        label.setObjectName("navLabel")
        nav.addWidget(label)
        self.font_combo = QComboBox()
        self.font_combo.setObjectName("fontCombo")
        self.font_combo.addItems(FONT_CHOICES)
        for index, family in enumerate(FONT_CHOICES):
            self.font_combo.setItemData(index, QFont(family), Qt.ItemDataRole.FontRole)
        self.font_combo.setMaxVisibleItems(14)
        self.font_combo.setCurrentText(self.data["settings"].get("font", "Segoe UI"))
        self.font_combo.currentTextChanged.connect(self.set_font)
        nav.addWidget(self.font_combo)
        self.font_size = QSpinBox()
        self.font_size.setRange(9, 16)
        self.font_size.setSuffix(" pt")
        self.font_size.setButtonSymbols(QSpinBox.ButtonSymbols.NoButtons)
        self.font_size.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.font_size.setValue(self.data["settings"].get("fontSize", 10))
        self.font_size.valueChanged.connect(self.set_font_size)
        size_controls = QHBoxLayout()
        size_controls.setSpacing(6)
        smaller = QPushButton("−")
        larger = QPushButton("+")
        for button, description, action in (
            (smaller, "Decrease font size", self.font_size.stepDown),
            (larger, "Increase font size", self.font_size.stepUp),
        ):
            button.setObjectName("fontSizeButton")
            button.setToolTip(description)
            button.setAccessibleName(description)
            button.setMinimumSize(42, 38)
            button.clicked.connect(action)
        size_controls.addWidget(smaller)
        size_controls.addWidget(self.font_size, 1)
        size_controls.addWidget(larger)
        nav.addLayout(size_controls)
        nav.addSpacing(16)
        self.status = QLabel("Saved to Google Drive")
        self.status.setObjectName("driveStatus")
        self.status.setWordWrap(True)
        nav.addWidget(self.status)
        update = QPushButton("Update")
        update.clicked.connect(self.update_app)
        nav.addWidget(update)
        reload_button = QPushButton("Reload from Drive")
        reload_button.clicked.connect(self.reload)
        nav.addWidget(reload_button)
        outer.addWidget(sidebar)

        main = QWidget()
        main.setObjectName("main")
        main_layout = QVBoxLayout(main)
        main_layout.setContentsMargins(28, 24, 28, 18)
        main_layout.setSpacing(16)
        header = QHBoxLayout()
        self.heading = QLabel()
        self.heading.setObjectName("heading")
        header.addWidget(self.heading)
        header.addStretch()
        new_group = QPushButton("+ Add category")
        new_group.setObjectName("primary")
        new_group.clicked.connect(self.add_group)
        header.addWidget(new_group)
        main_layout.addLayout(header)
        self.summary = QLabel()
        self.summary.setObjectName("summary")
        self.summary.setWordWrap(True)
        main_layout.addWidget(self.summary)
        self.methods = QLabel()
        self.methods.setObjectName("muted")
        self.methods.setWordWrap(True)
        main_layout.addWidget(self.methods)
        self.scroll = QScrollArea()
        self.scroll.setWidgetResizable(True)
        self.scroll.setFrameShape(QFrame.Shape.NoFrame)
        self.scroll.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAsNeeded)
        main_layout.addWidget(self.scroll, 1)
        outer.addWidget(main, 1)
        self.base_stylesheet = """
            QWidget {font-family:"__FONT_FAMILY__";font-size:__BASE_SIZE__pt;}
            QMainWindow, QWidget#main {background:#f3f6f8;color:#172b38;}
            QFrame#sidebar {background:#193a40;color:#e4f1ed;}
            QLabel#brand {font-size:__BRAND_SIZE__pt;font-weight:700;color:#ffffff;}
            QLabel#navLabel {font-weight:700;color:#a6c4c0;}
            QLabel#driveStatus {color:#cbe0dc;}
            QPushButton {background:#ffffff;color:#23444a;border:1px solid #c5d4d7;
              border-radius:6px;padding:7px 11px;font-weight:600;}
            QPushButton:hover {background:#e9f2f0;}
            QPushButton#navButton {text-align:left;padding:13px 15px;background:#21464c;
              border:0;color:#d4e6e3;font-size:__NAV_SIZE__pt;}
            QPushButton#navButton:checked {background:#d5ede1;color:#123c35;}
            QPushButton#primary {background:#187563;color:#ffffff;border:0;padding:11px 16px;}
            QPushButton#primary:hover {background:#125d50;}
            QPushButton#danger,QPushButton#rowDelete {color:#a43f42;}
            QPushButton#rowDelete {border:0;background:transparent;padding:0;font-size:__ICON_SIZE__pt;}
            QPushButton#fontSizeButton {font-size:__ICON_SIZE__pt;padding:2px 6px;}
            QLabel#dragHandle {color:#64748b;font-size:__ICON_SIZE__pt;}
            QLabel#heading {color:#000000;font-size:__HEADING_SIZE__pt;font-weight:700;}
            QLabel#summary {background:#e1f0e9;color:#123c35;border:1px solid #beddd1;
              font-size:__NAV_SIZE__pt;font-weight:600;padding:17px;border-radius:9px;}
            QLabel#muted {color:#61757c;}
            QFrame#groupCard {background:#ffffff;border:1px solid #d5e0e3;border-radius:10px;}
            QLabel#subtotal {font-weight:700;color:#176456;padding:4px 12px;}
            QCheckBox#excludeTotal {color:#172b38;spacing:6px;}
            QCheckBox#excludeTotal::indicator {width:18px;height:18px;}
            QLineEdit#groupName {background:transparent;border:1px solid transparent;
               color:#172b38;font-weight:700;font-size:__NAV_SIZE__pt;padding:4px;}
            QLineEdit#groupName:focus {background:#f4f8f8;border:1px solid #9cbdb5;border-radius:5px;}
            QTableWidget {background:#ffffff;border:1px solid #d6e0e3;
               gridline-color:#e3e9eb;selection-background-color:#8cc8bd;selection-color:#000000;}
            QTableWidget QLineEdit {color:#000000;background:#ffffff;
               selection-background-color:#b5e1d7;selection-color:#000000;}
            QHeaderView::section {background:#ecf2f3;color:#425a60;font-weight:600;
               padding:8px;border:0;border-bottom:1px solid #d5e0e3;}
            QComboBox,QSpinBox {background:white;color:#172b38;border:1px solid #c5d4d7;
              border-radius:5px;padding:6px;}
            QScrollArea {background:transparent;}
            QSplitter::handle {background:#d4e1df;border-radius:4px;}
            QSplitter::handle:hover {background:#88b9af;}
        """

    def apply_font(self):
        settings = self.data["settings"]
        family = settings.get("font", "Segoe UI")
        size = settings.get("fontSize", 10)
        QApplication.instance().setFont(QFont(family, size))
        stylesheet = self.base_stylesheet
        for token, value in {
            "FONT_FAMILY": family, "BASE_SIZE": size, "BRAND_SIZE": size + 5,
            "NAV_SIZE": size + 2, "ICON_SIZE": size + 5, "HEADING_SIZE": size + 12,
        }.items():
            stylesheet = stylesheet.replace(f"__{token}__", str(value))
        self.setStyleSheet(stylesheet)
        self.sidebar.setFixedWidth(max(232, self.brand.sizeHint().width() + 44))
        for card in self.cards:
            card.table.update_metrics()
        if self.income_splitter:
            self.income_splitter.updateGeometry()

    def set_font(self, font):
        self.data["settings"]["font"] = font
        self.apply_font()
        self.changed()

    def set_font_size(self, size):
        self.data["settings"]["fontSize"] = size
        self.apply_font()
        self.changed()

    def switch_page(self, page):
        if page != self.page:
            self.page = page
            self.render()
        else:
            self.nav_buttons[page].setChecked(True)

    def render(self, focus=None):
        scroll_pos = self.scroll.verticalScrollBar().value()
        if self.income_splitter:
            for index, size in enumerate(self.income_splitter.sizes()):
                group = self.income_splitter.widget(index).group
                self.income_card_sizes[group["id"]] = size
        self.income_splitter = None
        self.heading.setText(self.page.capitalize())
        for page, button in self.nav_buttons.items():
            button.setChecked(page == self.page)
        container = QWidget()
        container.setMinimumWidth(710)
        container.setStyleSheet("QWidget#categoryContainer {background:#f3f6f8;}")
        container.setObjectName("categoryContainer")
        layout = QVBoxLayout(container)
        layout.setContentsMargins(0, 0, 0, 6)
        layout.setSpacing(14)
        layout.setSizeConstraint(QLayout.SizeConstraint.SetMinimumSize)
        self.cards = []
        if self.page == "income" and self.groups:
            self.income_splitter = QSplitter(Qt.Orientation.Vertical)
            self.income_splitter.setChildrenCollapsible(False)
            self.income_splitter.setHandleWidth(10)
            layout.addWidget(self.income_splitter, 1)
        for group in self.groups:
            card = GroupCard(self, group)
            self.cards.append(card)
            if self.income_splitter:
                self.income_splitter.addWidget(card)
            else:
                layout.addWidget(card)
        if not self.groups:
            empty = QLabel("Add your first category to get started.")
            empty.setObjectName("muted")
            layout.addWidget(empty)
        if not self.income_splitter:
            layout.addStretch()
        self.scroll.setWidget(container)
        if self.income_splitter:
            self.income_splitter.setSizes([
                self.income_card_sizes.get(card.group["id"],
                                           max(150, 110 + len(card.group["rows"]) * 64))
                for card in self.cards
            ])
        self.scroll.verticalScrollBar().setValue(scroll_pos)
        self.refresh_totals()
        if focus:
            for card in self.cards:
                if card.group["id"] == focus:
                    self.scroll.ensureWidgetVisible(card)
                    table = card.table
                    if table.rowCount():
                        row = table.rowCount()-1
                        table.setCurrentCell(row, 1)
                        table.editItem(table.item(row, 1))
                    break

    def refresh_totals(self):
        for card in self.cards:
            card.refresh_total()
        groups = included_groups(self.groups)
        label = "Total Bills" if self.page == "bills" else "Total Income"
        pieces = [f"{len(self.groups)} categories", f"{label}: {money(sum(total(g) for g in groups))}"]
        self.summary.setText("     •     ".join(pieces))
        methods = account_totals(groups) if self.page == "bills" else {}
        self.methods.setText("Account totals    " + "   ·   ".join(
            f"{method} {money(cents)}" for method, cents in methods.items()) if methods else "")
        self.methods.setVisible(bool(methods))

    def changed(self):
        self.dirty = True
        self.refresh_totals()
        self.save()

    def save(self):
        temp = None
        try:
            current = fingerprint(self.path.read_bytes()) if self.path.exists() else None
            if current != self.saved_fingerprint:
                self.dirty = True
                self.status.setText("Drive changed. Reload before saving.")
                return False
            if not self.dirty and self.path.exists():
                return True
            raw = (json.dumps(self.data, indent=2, ensure_ascii=False) + "\n").encode("utf-8")
            temp = self.path.with_name(f".{self.path.name}.{uuid.uuid4().hex}.tmp")
            temp.write_bytes(raw)
            os.replace(temp, self.path)
            self.saved_fingerprint = fingerprint(raw)
            self.dirty = False
            self.status.setText("Saved to Google Drive")
            return True
        except OSError as error:
            self.status.setText(f"Unsaved — {error}")
            return False
        finally:
            if temp and temp.exists():
                try:
                    temp.unlink()
                except OSError:
                    pass

    def check_external(self):
        if self.dirty:
            self.save()
            return
        try:
            if self.path.exists() and fingerprint(self.path.read_bytes()) != self.saved_fingerprint:
                if not any(card.table.state() == QAbstractItemView.State.EditingState for card in self.cards):
                    self.reload()
        except (OSError, ValueError):
            self.status.setText("Drive temporarily unavailable")

    def update_app(self):
        if self.dirty and not self.save():
            QMessageBox.warning(self, "Update", "Your latest edits could not be saved. Please resolve the Drive issue first.")
            return
        try:
            latest = SOURCE_PATH.read_bytes()
            if fingerprint(latest) == SOURCE_HASH:
                QMessageBox.information(self, "Update", "Budget Planner is up to date.")
                return
            compile(latest, str(SOURCE_PATH), "exec")
        except (OSError, SyntaxError) as error:
            QMessageBox.warning(self, "Update", f"The update is not ready yet.\n{error}")
            return
        geometry = bytes(self.saveGeometry().toBase64()).decode("ascii")
        started, _ = QProcess.startDetached(
            sys.executable, ["-B", str(SOURCE_PATH), "--page", self.page, "--geometry", geometry],
            str(SOURCE_PATH.parent)
        )
        if started:
            self.close()
        else:
            QMessageBox.warning(self, "Update", "Could not start the updated version.")

    def reload(self):
        if self.dirty:
            answer = QMessageBox.question(self, "Reload budget",
                                          "Discard unsaved edits and reload from Drive?")
            if answer != QMessageBox.StandardButton.Yes:
                return
        try:
            self.data = self.read_data()
            self.dirty = False
            self.status.setText("Saved to Google Drive")
            self.font_combo.blockSignals(True)
            self.font_size.blockSignals(True)
            self.font_combo.setCurrentText(self.data["settings"].get("font", "Segoe UI"))
            self.font_size.setValue(self.data["settings"].get("fontSize", 10))
            self.font_combo.blockSignals(False)
            self.font_size.blockSignals(False)
            self.apply_font()
            self.render()
        except (OSError, ValueError) as error:
            self.status.setText(f"Could not reload: {error}")

    def add_group(self):
        group = dict(id=uuid.uuid4().hex, name="New category", rows=[], excludeFromTotal=False)
        self.groups.append(group)
        self.changed()
        self.render()
        self.cards[-1].findChild(QLineEdit).setFocus()
        self.cards[-1].findChild(QLineEdit).selectAll()

    def rename_group(self, group, editor):
        name = editor.text().strip() or group["name"]
        editor.setText(name)
        if name != group["name"]:
            group["name"] = name
            self.changed()

    def delete_group(self, group):
        if QMessageBox.question(self, "Delete category",
                                f"Are you sure you want to delete the category \"{group['name']}\" "
                                f"and its {len(group['rows'])} entries?",
                                QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
                                QMessageBox.StandardButton.No) == QMessageBox.StandardButton.Yes:
            self.groups.remove(group)
            self.changed()
            self.render()

    def add_row(self, group):
        group["rows"].append(new_row())
        self.changed()
        self.render(group["id"])

    def delete_row(self, group, row):
        if QMessageBox.question(self, "Delete line",
                                f"Are you sure you want to delete the line \"{row['name'] or 'New entry'}\"?",
                                QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No,
                                QMessageBox.StandardButton.No) == QMessageBox.StandardButton.Yes:
            group["rows"].remove(row)
            self.changed()
            self.render()

    def move_row(self, payload, target_id, index):
        source = next((g for g in self.groups if g["id"] == payload["group"]), None)
        target = next((g for g in self.groups if g["id"] == target_id), None)
        if not source or not target:
            return
        row = next((r for r in source["rows"] if r["id"] == payload["row"]), None)
        if row is None:
            return
        old_index = source["rows"].index(row)
        if source is target and old_index < index:
            index -= 1
        source["rows"].remove(row)
        target["rows"].insert(index, row)
        self.changed()
        self.render()

    def move_group(self, source_id, target_id, after):
        if source_id == target_id:
            return
        source = next((g for g in self.groups if g["id"] == source_id), None)
        target = next((g for g in self.groups if g["id"] == target_id), None)
        if source and target:
            self.groups.remove(source)
            self.groups.insert(self.groups.index(target) + int(after), source)
            self.changed()
            self.render()

    def closeEvent(self, event):
        if self.dirty and not self.save():
            if QMessageBox.question(self, "Unsaved edits",
                                    "The budget could not be saved. Discard unsaved edits and close?") != QMessageBox.StandardButton.Yes:
                event.ignore()
                return
        event.accept()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--page", choices=("bills", "income"), default="bills")
    parser.add_argument("--geometry", default="")
    args = parser.parse_args()
    app = QApplication(sys.argv)
    app.setWindowIcon(budget_icon())
    try:
        window = BudgetWindow(page=args.page)
    except (OSError, ValueError, KeyError) as error:
        QMessageBox.critical(None, "Budget Planner", f"Cannot open budget data:\n{error}")
        return 1
    if args.geometry:
        window.restoreGeometry(QByteArray.fromBase64(args.geometry.encode("ascii")))
    window.show()
    return app.exec()


if __name__ == "__main__":
    sys.exit(main())

