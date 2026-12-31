# Ghidra PyGhidra 关键字符串交叉引用定位脚本（安全索引模式）
# 用法:
#   export METEOR_RE_OUT="$PWD/re_out"
#   analyzeHeadless <proj> MeteorProj -process Meteor.exe -noanalysis \
#       -scriptPath <thisDir> -postScript qinggong_xref.py
#
# 默认仅导出命中字符串与引用函数地址的索引报告；仅当显式设 EXPORT_DECOMP=1 时才在本地导出伪代码。
import os

OUT_DIR = os.environ.get("METEOR_RE_OUT", os.path.join(os.getcwd(), "re_out"))
EXPORT_DECOMP = os.environ.get("EXPORT_DECOMP") == "1"
os.makedirs(OUT_DIR, exist_ok=True)

KEY_STRINGS = {
    "JUMP", "jump", "Jump", "Crouch", "crouch", "Dodge", "dodge",
    "walknoise", "BeginPose", "defensepose", "nextpose", "targetpose",
    "KEY_speed", "KEY_nextpose", "KEY_defensepose", "KEY_pose",
    "ChangeBehavior", "PlayerPerform", "IsPerforming", "StopPerform",
    "Perform", "ReBorn", "behit!", "Guard hit!", "RobotHit", "GunHit",
    "behit", "dead", "aggress", "attack", "patrol", "follow", "idle",
    "wait", "faceto", "guard", "waypoint", "Load Pose Fail %s",
    "Pose Structure Error", "Pose field error",
}

from ghidra.app.decompiler import DecompInterface, DecompileOptions
from ghidra.util.task import ConsoleTaskMonitor

monitor = ConsoleTaskMonitor()
fm = currentProgram.getFunctionManager()
listing = currentProgram.getListing()

total_strings = 0
funcs_to_inspect = {}

data_iter = listing.getDefinedData(True)
for data in data_iter:
    if monitor.isCancelled():
        break
    val = data.getValue()
    if not isinstance(val, str):
        continue
    total_strings += 1
    addr = data.getAddress()
    if val in KEY_STRINGS:
        for ref in currentProgram.getReferenceManager().getReferencesTo(addr):
            f = fm.getFunctionContaining(ref.getFromAddress())
            if f is not None:
                fa = str(f.getEntryPoint())
                funcs_to_inspect.setdefault(fa, set()).add(val)

print("Total defined strings: %d" % total_strings)
print("Functions referencing key strings: %d" % len(funcs_to_inspect))

summary = []
for fa in sorted(funcs_to_inspect.keys()):
    f = fm.getFunctionAt(currentProgram.getAddressFactory().getAddress(fa))
    if f is None:
        continue
    summary.append("%s @ %s  <-  %s" % (f.getName(), fa, ", ".join(sorted(funcs_to_inspect[fa]))))

with open(os.path.join(OUT_DIR, "qinggong_funcs_index.txt"), "w", encoding="utf-8") as fh:
    fh.write("\n".join(summary) + "\n")

if EXPORT_DECOMP:
    decomp_dir = os.path.join(OUT_DIR, "decomp")
    os.makedirs(decomp_dir, exist_ok=True)
    options = DecompileOptions()
    di = DecompInterface()
    di.setOptions(options)
    di.openProgram(currentProgram)
    for fa in sorted(funcs_to_inspect.keys()):
        f = fm.getFunctionAt(currentProgram.getAddressFactory().getAddress(fa))
        if f is None:
            continue
        res = di.decompileFunction(f, 120, monitor)
        c = res.getDecompiledFunction().getC() if res.getDecompiledFunction() else "// decompile failed"
        name = f.getName().replace("[", "_").replace("]", "_")
        fname = "%s_%s.c" % (fa.replace(":", "_"), name)
        with open(os.path.join(decomp_dir, fname), "w", encoding="utf-8") as fh:
            fh.write("// function %s @ %s\n// key strings: %s\n\n%s" % (
                name, fa, ", ".join(sorted(funcs_to_inspect[fa])), c))

print("=== indexed %d functions (EXPORT_DECOMP=%s) ===" % (len(summary), EXPORT_DECOMP))
for s in summary:
    print(s)
