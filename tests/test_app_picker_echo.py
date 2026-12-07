import sys, os
os.environ['QT_QPA_PLATFORM'] = 'offscreen'
sys.path.insert(0, 'pc'); sys.path.insert(0, 'pc/server')
from PySide6.QtWidgets import QApplication
from PySide6.QtCore import Qt
import pc_app

app = QApplication.instance() or QApplication(sys.argv)

# 1. 验证 _load_apps 回显：已添加的勾上
dlg = pc_app.AppPickerDialog(None, existing=[
    {"name": "Chrome", "path": "C:\\Program Files\\Chrome\\chrome.exe"},
])
# 模拟扫描结果注入（覆盖 _load_apps 的扫描源）
pc_app.scan_installed_apps = lambda: [
    ("Chrome", "C:\\Program Files\\Chrome\\chrome.exe"),
    ("微信", "C:\\WeChat.exe"),
]
dlg._load_apps()
states = [(it.text(), it.checkState()) for it in dlg._items_x] if False else None
# 直接从 list 读
res = []
for i in range(dlg.list.count()):
    it = dlg.list.item(i)
    res.append((it.text(), it.checkState() == Qt.Checked))
print("回显状态:", res)
assert res == [("Chrome", True), ("微信", False)], res
print("ECHO_OK")

# 2. 验证增删同步逻辑（复刻 add_custom_app 核心）
apps = [
    {"name": "Chrome", "path": "C:\\Program Files\\Chrome\\chrome.exe"},
    {"name": "手动添加", "path": "D:\\mytool.exe"},  # 不在扫描列表
]
scanned = {"c:\\program files\\chrome\\chrome.exe", "c:\\wechat.exe"}
picked = [("微信", "C:\\WeChat.exe")]  # 用户取消 Chrome、勾微信
old_paths = {str(a.get("path", "")).lower() for a in apps}
kept = [a for a in apps if str(a.get("path", "")).lower() not in scanned]
final = list(kept)
final_names = {str(a.get("name", "")) for a in final}
for name, path in picked:
    name = str(name).strip()
    if not name: continue
    if any(str(a.get("path", "")).lower() == path.lower() for a in final): continue
    if name in final_names: continue
    final.append({"name": name, "path": path}); final_names.add(name)
new_paths = {str(a.get("path", "")).lower() for a in final}
print("变更后:", final)
assert any(a["name"] == "手动添加" for a in final), "手动添加的应保留"
assert any(a["name"] == "微信" for a in final), "新勾选的应加入"
assert not any(a["name"] == "Chrome" for a in final), "取消勾选的应移除"
print("SYNC_OK")
