#!/usr/bin/env python3
"""Qt 绑定兼容层：优先 PySide6（Qt 6，Win10+ 主包），缺失时回退 PySide2（Qt 5.15，Win7 兼容包）。

两代绑定 API 高度一致：PySide2 5.15.2+ 默认开启「枚举宽容模式」，
`Qt.PenCapStyle.RoundCap` 这类新式作用域枚举写法可直接使用。
业务代码一律 `from qt import *`，不要直接 import PySide6 / PySide2。
"""
from __future__ import annotations

try:
    from PySide6.QtCore import *  # noqa: F401,F403
    from PySide6.QtGui import *  # noqa: F401,F403
    from PySide6.QtWidgets import *  # noqa: F401,F403
    from PySide6.QtNetwork import QLocalServer, QLocalSocket  # noqa: F401
    QT_BINDING = "PySide6"
except ImportError:  # Win7 兼容包：Python 3.8 + PySide2（Qt 5.15 仍支持 Win7）
    from PySide2.QtCore import *  # noqa: F401,F403
    from PySide2.QtGui import *  # noqa: F401,F403
    from PySide2.QtWidgets import *  # noqa: F401,F403
    from PySide2.QtNetwork import QLocalServer, QLocalSocket  # noqa: F401
    QT_BINDING = "PySide2"
    # PySide2 只有 exec_()，补上 PEP8 的 exec 别名，业务代码无需分支
    if not hasattr(QDialog, "exec"):
        QDialog.exec = QDialog.exec_
    if not hasattr(QApplication, "exec"):
        QApplication.exec = QApplication.exec_
