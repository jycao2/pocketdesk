import sys, os
os.environ['QT_QPA_PLATFORM'] = 'offscreen'
sys.path.insert(0, 'pc'); sys.path.insert(0, 'pc/server')
from PySide6.QtWidgets import QApplication
from PySide6.QtCore import Qt, QTimer
import pc_app

app = QApplication.instance() or QApplication(sys.argv)

# 测试弹窗构造 + 列表填充（用假数据避免真实 PowerShell 慢）
dlg = pc_app.AppPickerDialog(None, existing=[{"name": "已存在", "path": "C:\\x\\a.exe"}])
print("dialog constructed:", dlg is not None)
print("search box:", dlg.search is not None)
print("list widget:", dlg.list is not None)

# 注入假程序项，验证勾选收集
items = []
for name, path in [("微信", "C:\\WeChat.exe"), ("Chrome", "C:\\chrome.exe")]:
    it = pc_app.QListWidgetItem(name)
    it.setFlags(it.flags() | Qt.ItemIsUserCheckable)
    it.setCheckState(Qt.Unchecked)
    it.setData(Qt.UserRole, path)
    dlg.list.addItem(it)
    dlg._items.append((name.lower(), path.lower(), it, path.lower() in dlg._existing_paths))
    items.append(it)

# 勾选第一项（微信）
items[0].setCheckState(Qt.Checked)
dlg._confirm()
print("picked:", dlg.picked)
assert dlg.picked == [("微信", "C:\\WeChat.exe")], dlg.picked
print("CHECK_OK")
