// MeteorTargetDiscovery.java — 整合已验证的指针表解码、跳转表解析与核心函数边界补建脚本
//
// 整合自实测有效的定标阶段脚本（已剔除无效/0命中探针）：
//   1) 队列全局 0x0066629c 引用定位（原 Xref3）
//   2) .data/.rdata 行为指针表 0x5aee80 / 0x5ca398 解码与查表函数追踪（原 Xref5）
//   3) 控制器虚表槽位、MoveState/跳跃/跑墙/根运动/事件总线边界补建与校验（原 Xref7/9/10/11/12/13/14）
//   4) 事件总线 0x4bb800 跳转表（0x4bbfe8，51 个 case）DWORD 还原（原 Xref14）
//
// 默认仅导出函数地址/边界/指针表/跳转表结构报告至 $METEOR_RE_OUT/target_discovery.txt；
// 仅当显式设置 EXPORT_DECOMP=1 时才在本地落盘伪代码供离线分析。
import ghidra.app.script.GhidraScript;
import ghidra.app.decompiler.DecompInterface;
import ghidra.app.decompiler.DecompileOptions;
import ghidra.app.decompiler.DecompileResults;
import ghidra.program.model.address.Address;
import ghidra.program.model.address.AddressFactory;
import ghidra.program.model.listing.Function;
import ghidra.program.model.listing.FunctionManager;
import ghidra.program.model.mem.Memory;
import ghidra.program.model.symbol.Reference;
import java.io.File;
import java.io.PrintWriter;
import java.util.*;

public class MeteorTargetDiscovery extends GhidraScript {

    private static final String[] VERIFIED_CORE_ADDRS = {
        // 行为与队列入口
        "004f94a0", "004f9720", "00504f50",
        "00503970", "005039f0", "00503a00", "00503b30", "00503e00",
        "00504560", "00504700", "005048f0", "005049d0", "00504a70", "00504be0",
        "00500be0", "00500c40", "00500c60", "00500fd0", "00500c00",
        "00501070", "00501010", "00501240", "005012a0", "00501730", "00501160",
        "004fcc00", "004fd4c0", "004fd530", "004fd630", "004fe0c0",
        "004fa210", "004fe330", "004f9690", "004fcf00", "004fced0",
        // 轻功 / 物理 / 控制器槽位
        "004cc0e0", "004ce2a0", "004cf5b0", "004d0510", "004cc0a0", "004d0d90",
        "004ccc70", "004cd200", "004cd3b0", "004cc840", "004cf540", "004cf1e0",
        "004ceb50", "004d0f60", "00502e10", "004cbc90", "004ce820", "004cfca0",
        "004ccf7a", "004cccb0", "004cf770", "004cf8c0", "004cf4c0", "004cfd20",
        // 状态机 / 朝向 / 事件执行 / 根运动 / 事件总线
        "004ce3d0", "004cdf90", "004cfb00", "004ce540", "004ce6d0", "004d04a0",
        "004a9770", "004a92f0", "004a9440", "004a93c0", "004a92d0", "004a9790",
        "00493a00", "004f0c10", "004f1920", "004f1730", "004ba240", "004bc520",
        "004b9d30", "004f1a60", "004f1d70", "004bb800", "004ce850",
        // 扩展控制器辅助槽
        "004cb790", "004cbf10", "004cfce0", "004d04d0", "004ce210", "004d0520",
        "004d0530", "004d0500", "004cfc80", "004d1e80", "004ce520", "004d0cd0",
        "004d0d50", "004d0d70", "004d0d30", "004d02d0", "004d02e0", "004d02f0",
        "004cb7c0", "004cb7d0", "004cb7f0", "004cb800", "004cdd10", "004cdd20",
        "004cdd30", "004cdd50", "004cbe10", "004cbeb0", "004ce060", "004ce070",
        "004cfbe0", "004cb820", "004d0db0", "004cb6c0", "004cb700", "004ce2d0",
        "004ce2f0", "004cc110", "004cb5f0", "004d0250", "004ce160", "004ce310",
        "004d0dc0", "004d0e00", "004d0d00", "004d1e90", "004d11c0", "004d15c0",
        "004d15f0", "004d1630", "004d1710", "004d1540", "004d1620", "004d1110",
        "004cfc00", "004cbce0", "004cc600", "004ce230", "004ce250", "004cb260",
    };

    private String readAscii(Memory mem, Address addr) {
        try {
            byte[] b = new byte[48];
            mem.getBytes(addr, b);
            int n = 0;
            while (n < b.length && b[n] >= 0x20 && b[n] < 0x7f) n++;
            if (n == 0 || n >= 47) return null;
            return new String(b, 0, n);
        } catch (Exception e) {
            return null;
        }
    }

    private Function ensureFunction(FunctionManager fm, Address addr) throws Exception {
        Function f = fm.getFunctionAt(addr);
        if (f == null) f = getFunctionContaining(addr);
        if (f == null) {
            disassemble(addr);
            f = createFunction(addr, null);
        }
        return f;
    }

    @Override
    public void run() throws Exception {
        String outEnv = System.getenv("METEOR_RE_OUT");
        File outDir = new File((outEnv != null && !outEnv.trim().isEmpty()) ? outEnv.trim() : "./re_out");
        outDir.mkdirs();

        boolean exportDecomp = "1".equals(System.getenv("EXPORT_DECOMP"));
        DecompInterface di = null;
        File decompDir = new File(outDir, "decomp");
        if (exportDecomp) {
            decompDir.mkdirs();
            di = new DecompInterface();
            di.setOptions(new DecompileOptions());
            di.openProgram(currentProgram);
        }

        FunctionManager fm = currentProgram.getFunctionManager();
        Memory mem = currentProgram.getMemory();
        AddressFactory af = currentProgram.getAddressFactory();

        PrintWriter report = new PrintWriter(new File(outDir, "target_discovery.txt"), "UTF-8");

        // 1) 队列全局 0x0066629c 引用定位
        Set<Address> targetSet = new TreeSet<>();
        Address queueAddr = af.getAddress("0066629c");
        report.println("=== 1. Queue 0x0066629c Xrefs ===");
        for (Reference ref : currentProgram.getReferenceManager().getReferencesTo(queueAddr)) {
            Function f = fm.getFunctionContaining(ref.getFromAddress());
            if (f != null) {
                targetSet.add(f.getEntryPoint());
                report.println("  ref " + ref.getFromAddress() + " -> " + f.getName() + " @ " + f.getEntryPoint());
            }
        }

        // 2) 指针表 0x5aee80 / 0x5ca398 解码
        report.println("\n=== 2. Pointer Tables (0x5aee80, 0x5ca398) ===");
        String[][] regions = {
            {"005aee80", "0x200"},
            {"005ca398", "0x40"},
        };
        for (String[] r : regions) {
            Address base = af.getAddress(r[0]);
            int len = Integer.decode(r[1]);
            byte[] buf = new byte[len];
            mem.getBytes(base, buf);
            report.println("-- table " + r[0] + " --");
            for (int i = 0; i + 4 <= len; i += 4) {
                int v = (buf[i] & 0xff) | ((buf[i + 1] & 0xff) << 8)
                      | ((buf[i + 2] & 0xff) << 16) | ((buf[i + 3] & 0xff) << 24);
                String extra = "";
                if (v >= 0x00401000 && v <= 0x00600000) {
                    String s = readAscii(mem, af.getAddress(String.format("%08x", v)));
                    if (s != null) extra = " \"" + s + "\"";
                }
                if (!extra.isEmpty()) {
                    report.println(String.format("  %08x: %08x%s", base.getOffset() + i, v, extra));
                }
            }
        }

        // 3) 核心 VA 补建函数与边界校验
        report.println("\n=== 3. Verified Core Functions ===");
        for (String hex : VERIFIED_CORE_ADDRS) {
            targetSet.add(af.getAddress(hex));
        }

        int okCount = 0;
        for (Address addr : targetSet) {
            Function f = ensureFunction(fm, addr);
            if (f == null) {
                report.println("  MISS " + addr);
                continue;
            }
            okCount++;
            report.println("  OK " + f.getEntryPoint() + " " + f.getName() + " body=" + f.getBody());
            if (exportDecomp && di != null) {
                DecompileResults res = di.decompileFunction(f, 180, monitor);
                String c = (res.getDecompiledFunction() != null) ? res.getDecompiledFunction().getC() : "// fail";
                PrintWriter fw = new PrintWriter(new File(decompDir,
                    f.getEntryPoint().toString().replace(":", "_") + "_" + f.getName().replaceAll("[\\[\\]]", "_") + ".c"), "UTF-8");
                fw.println("// " + f.getName() + " @ " + f.getEntryPoint() + " body=" + f.getBody());
                fw.print(c);
                fw.close();
            }
        }

        // 4) 事件总线 0x4bb800 跳转表 0x4bbfe8 (case 3..53)
        report.println("\n=== 4. Event Bus Jump Table 0x4bbfe8 (cases 3..53) ===");
        byte[] jt = new byte[51 * 4];
        mem.getBytes(af.getAddress("004bbfe8"), jt);
        for (int i = 0; i < 51; i++) {
            int off = i * 4;
            int target = (jt[off] & 0xff) | ((jt[off + 1] & 0xff) << 8)
                       | ((jt[off + 2] & 0xff) << 16) | ((jt[off + 3] & 0xff) << 24);
            report.println(String.format("  case 0x%02x (%2d) -> 0x%08x", i + 3, i + 3, target));
        }

        report.close();
        println("=== MeteorTargetDiscovery done: verified=" + okCount + " (EXPORT_DECOMP=" + exportDecomp + ") ===");
    }
}
