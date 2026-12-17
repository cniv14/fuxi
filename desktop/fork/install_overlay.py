"""Apply the Fuxi component overlay to the pinned librime checkout."""

from pathlib import Path
import subprocess


ROOT = Path(__file__).resolve().parents[1]
RIME = ROOT / "librime"
REVISION = "7dc0efbcd7b920affda3f922822dd46cdbdc6b03"


def insert(path, marker, text):
    original = path.read_text(encoding="utf-8")
    if text not in original:
        if original.count(marker) != 1:
            raise RuntimeError(f"Unexpected upstream structure: {path}")
        path.write_text(original.replace(marker, text + marker), encoding="utf-8", newline="\n")


if __name__ == "__main__":
    revision = subprocess.check_output(["git", "-C", str(RIME), "rev-parse", "HEAD"], text=True).strip()
    if revision != REVISION:
        raise RuntimeError(f"Expected librime revision {REVISION}, got {revision}")
    insert(RIME / "src" / "rime" / "gear" / "gears_module.cc", "static void rime_gears_initialize()",
           "void fuxi_register_translator();\n\n")
    insert(RIME / "src" / "rime" / "gear" / "gears_module.cc", "  // translators\n",
           "  fuxi_register_translator();\n\n")
    cmake = RIME / "src" / "CMakeLists.txt"
    insert(cmake, "  rime_setup_library(rime)\n", """  target_sources(rime PRIVATE
    ${PROJECT_SOURCE_DIR}/../core.cpp
    ${PROJECT_SOURCE_DIR}/../fork/translator.cpp)
  set_target_properties(rime PROPERTIES OUTPUT_NAME fuxi-rime)
""")
