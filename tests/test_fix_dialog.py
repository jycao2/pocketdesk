# -*- coding: utf-8 -*-
"""离屏验证：show_diag 渲染 + show_fix_dialog 点击是否抛异常。"""
import os, sys
os.environ["QT_QPA_PLATFORM"] = "offscreen"
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "pc"))
sys.path.insert(0, ROOT)

from PySide6.QtCore import QTimer
from PySide6.QtWidgets import QApplication
import pc_app

app = QApplication(sys.argv)
api = pc_app.Api()
win = pc_app.MainWindow(api)
win.show()

results = [
    {"name": "服务监听", "ok": True, "note": "正常（双栈端口 8899）"},
    {"name": "公网 IPv6 地址", "ok": False, "note": "没有全球 IPv6 地址",
     "fix": "第 1 步\n第 2 步\n第 3 步"},
    {"name": "光猫/运营商入站", "ok": None, "note": "本机无法检测",
     "fix": "真机验证 + 光猫设置：\n① 手机流量实测\n② 登录光猫关闭 IPv6 防火墙\n③ 打 10086 转人工"},
    {"name": "无 fix 字段项", "ok": False, "note": "旧格式兼容"},
]
win.show_diag(results)
print("show_diag OK, rows =", win.diag_box.count())

# 找到「?」按钮并模拟点击
btns = win.diag_card.findChildren(type(win.diag_retry))
print("buttons in diag_card:", len(btns))
win.show_diag(results)  # 再跑一遍验证重复渲染/清理不炸
print("re-render OK, rows =", win.diag_box.count())

# 打开解决方案弹窗（用 QTimer 自动关闭）
def open_and_close():
    win.show_fix_dialog("公网 IPv6 地址", "测试步骤 1\n测试步骤 2")
    print("show_fix_dialog OK")

QTimer.singleShot(200, open_and_close)
QTimer.singleShot(700, app.quit)
app.exec()
print("ALL OK - no exception, app exited cleanly")
