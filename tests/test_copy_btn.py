# -*- coding: utf-8 -*-
"""离屏点击「复制配对码」按钮，验证 handler 与按钮反馈。"""
import os, sys
os.environ["QT_QPA_PLATFORM"] = "offscreen"
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "pc"))
sys.path.insert(0, ROOT)

from PySide6.QtCore import QTimer
from PySide6.QtTest import QTest
from PySide6.QtCore import Qt
from PySide6.QtWidgets import QApplication
import pc_app

app = QApplication(sys.argv)
api = pc_app.Api()
win = pc_app.MainWindow(api)
win.show()

def step1():
    win.code_label.setText("123456")
    QTest.mouseClick(win.copy_btn, Qt.MouseButton.LeftButton)
    print("after click, btn text =", win.copy_btn.text())
    print("clipboard =", repr(app.clipboard().text()))
    # 再点一次（连点路径）
    QTest.mouseClick(win.copy_btn, Qt.MouseButton.LeftButton)
    print("second click OK, btn text =", win.copy_btn.text())
    QTimer.singleShot(3500, step2)

def step2():
    print("after 3.5s, btn text =", win.copy_btn.text())
    app.quit()

QTimer.singleShot(200, step1)
app.exec()
print("DONE no exception")
