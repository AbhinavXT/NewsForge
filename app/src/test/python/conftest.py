import os
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "main" / "python"))
os.environ["TICKERFORGE_HOME"] = tempfile.mkdtemp()
