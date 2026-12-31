// Phase1Export.java (v2 校准版) — 《流星蝴蝶剑 9.07》核心虚表、4 层调用图与语义清单导出脚本
//
// 用法 (Ghidra 12.2 Headless):
//   export METEOR_RE_OUT="$PWD/data_out"
//   analyzeHeadless <projDir> MeteorProj -process Meteor.exe -noanalysis \
//       -scriptPath <thisDir> -postScript Phase1Export.java
//
// 默认仅导出结构化元数据 JSON（vtables.json / callgraph.json / semantics.json / manifest.json），
// 不输出任何反编译 C 源码；仅当显式设置 EXPORT_DECOMP=1 且提供 DECOMP_ALL_DIR 时才在本地导出辅助视图。
import ghidra.app.script.GhidraScript;
import ghidra.app.decompiler.DecompInterface;
import ghidra.app.decompiler.DecompileOptions;
import ghidra.app.decompiler.DecompileResults;
import ghidra.program.model.listing.*;
import ghidra.program.model.address.Address;
import ghidra.program.model.address.AddressFactory;
import ghidra.program.model.symbol.*;
import ghidra.program.model.mem.Memory;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class Phase1Export extends GhidraScript {

    static String getOutDir() {
        String env = System.getenv("METEOR_RE_OUT");
        return (env != null && !env.trim().isEmpty()) ? env.trim() : "./data_out";
    }

    static final Object[][] VTABLES = {
        {"controller_9.07", 0x5aa6a8L},
        {"char_9.07",       0x5a9fe0L},
        {"global_9.07",     0x5a9068L},
        {"controller_base", 0x5aa658L},
        {"weapon_共享状态表", 0x5ab180L},
        {"bp_vtable_a(蓝图)", 0x5ae1d8L},
        {"bp_vtable_b(蓝图)", 0x5a9ed8L},
        {"render_ptr_table(蓝图 0x5c7c80)", 0x5c7c80L},
    };

    // 控制器 130 槽完整映射（0x4cc130 的 virtual_callees 注记）
    static final long[] CTRL_VT = {
        0x4cad80, 0x4cc130, 0x4e8500, 0x4a9770, 0x4a92f0, 0x4a9440, 0x4a93c0, 0x4a92d0, 0x4a9790, 0x4cb150,
        0x4cbc90, 0x4a96c0, 0x4a9670, 0x4a92e0, 0x4cb130, 0x4ce820, 0x4cfca0, 0x4d0aa0, 0x4d03f0, 0x4ce230,
        0x4ce250, 0x4cb260, 0x4cfc00, 0x4cc0e0, 0x4cbce0, 0x4cc600, 0x4cf770, 0x4cf7d0, 0x4cf8c0, 0x4cfb00,
        0x4cccb0, 0x4cf4c0, 0x4cc840, 0x4ccc70, 0x4cc650, 0x4d1e60, 0x4cc730, 0x4ce3c0, 0x4cfd20, 0x4cfd70,
        0x4cff40, 0x4d0350, 0x4ce2a0, 0x4ce1d0, 0x4ce1a0, 0x4ce100, 0x4ce130, 0x4ce340, 0x4d0540, 0x4d0ac0,
        0x4ce850, 0x4ce080, 0x4cdd60, 0x4cde90, 0x4cdef0, 0x4ce010, 0x4ce3d0, 0x4cd200, 0x4cd3b0, 0x4cde00,
        0x4cdf90, 0x4d0d10, 0x4d01f0, 0x4ceb50, 0x4cf1e0, 0x4cf540, 0x4cf5b0, 0x4cb790, 0x4cf870, 0x4cbf10,
        0x4cfce0, 0x4d04d0, 0x4ce210, 0x4d0520, 0x4d0530, 0x4d0500, 0x4d0510, 0x4cfc80, 0x4d1e80, 0x4ce540,
        0x4ce6d0, 0x4ce520, 0x4e8500, 0x4d04a0, 0x4d0cd0, 0x4d0d50, 0x4d0d70, 0x4d0d30, 0x4d02d0, 0x4d02e0,
        0x4d02f0, 0x4cc0a0, 0x4cb7c0, 0x4cb7d0, 0x4cb7f0, 0x4cb800, 0x4cdd10, 0x4cdd20, 0x4cdd30, 0x4cdd50,
        0x4cbe10, 0x4cbeb0, 0x4ce060, 0x4ce070, 0x4cfbe0, 0x4cb820, 0x4d0db0, 0x4cb6c0, 0x4cb700, 0x4ce2d0,
        0x4ce2f0, 0x4d0d90, 0x4cc110, 0x4cb5f0, 0x4d0250, 0x4ce160, 0x4ce310, 0x4d0dc0, 0x4d0e00, 0x4d0d00,
        0x4d1e90, 0x4d11c0, 0x4d15c0, 0x4d15f0, 0x4d1630, 0x4d1710, 0x4d1540, 0x4d1620, 0x4d1110, 0x4d1740,
    };

    // Tick 调度树根: 核心虚调用目标（确保调用图主干不因间接调用断链）
    static final Object[][] ROOTS = {
        {"controller主更新(每角色每帧)", 0x4cc130L},
        {"AI行为tick", 0x4fb770L},
        {"动画/模型步进(0055d910)", 0x55d910L},
        {"PlayPose/SetAction(0055d260)", 0x55d260L},
        {"全局单例访问器", 0x487830L},
        {"事件总线", 0x4bb800L},
        {"跳跃执行器 vt+0x108", 0x4cf5b0L},
        {"移动积分器", 0x4cd3b0L},
        {"三轴sweep碰撞 vt+0xfc", 0x4ceb50L},
        {"单轴sweep vt+0x100", 0x4cf1e0L},
        {"空中蹬墙跳 vt+0x80", 0x4cc840L},
        {"跑墙进入/蹬离 vt+0x78", 0x4cccb0L},
        {"蹬墙状态→Pose vt+0x84", 0x4ccc70L},
        {"跑墙物理 vt+0xe4", 0x4cd200L},
        {"双击闪避执行器 vt+0x114", 0x4cbf10L},
        {"输入采样 vt+0x1c4", 0x4cb5f0L},
        {"操作锁 vt+0x180", 0x4cdd10L},
        {"出招态物理 vt+0xe0", 0x4ce3d0L},
        {"受击态物理 vt+0xcc", 0x4ce080L},
        {"闪避态物理 vt+0xd4", 0x4cde90L},
        {"防御态物理 vt+0xf0", 0x4cdf90L},
        {"锁定朝向对齐 vt+0x13c", 0x4ce540L},
        {"蓄力/跳过门 vt+0x104", 0x4cf540L},
        {"出招完成判定(武器vt+0x38)", 0x4dd0a0L},
        {"动画完成判定", 0x55c300L},
        {"飞轮操作锁例外", 0x4dfc70L},
        {"最近点射线", 0x5644f0L},
        {"布尔射线遮挡", 0x564760L},
        {"碰撞网格查询", 0x561c60L},
        {"碰撞网格构建", 0x562dd0L},
        {"绘制三角形(render锚)", 0x475150L},
        {"渲染后端选择(写0x5c7c60表)", 0x474a90L},
    };

    String outDir;
    DecompInterface di;
    FunctionManager fm;
    Memory mem;
    int exported = 0, reused = 0;
    long edgeTotal = 0;

    String jesc(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"') b.append("\\\"");
            else if (c == '\\') b.append("\\\\");
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append("\"").toString();
    }

    boolean inCode(long a) { return a >= 0x401000L && a < 0x5a7000L; }

    boolean inRange(long a, long lo, long hi) { return a >= lo && a < hi; }

    boolean refsRenderTables(Function f) {
        try {
            InstructionIterator it = currentProgram.getListing().getInstructions(f.getBody(), true);
            while (it.hasNext()) {
                Instruction ins = it.next();
                for (Reference r : ins.getReferencesFrom()) {
                    long to = r.getToAddress().getOffset();
                    if (inRange(to, 0x5c7c60L, 0x5c7d00L)) return true;
                }
            }
        } catch (Exception e) { }
        return false;
    }

    String layerOf(long a) {
        if (inRange(a, 0x475000L, 0x476000L)) return "render_dx";
        if (a == 0x47ec40L || a == 0x47ecf0L) return "math";
        if (inRange(a, 0x401000L, 0x42d000L)) return "stl_rt";
        if (a == 0x4e8500L) return "runtime_logger_nop";
        return "logic";
    }

    String layerOf(Function f) {
        if (refsRenderTables(f)) return "render_dx";
        return layerOf(f.getEntryPoint().getOffset());
    }

    void write(String file, String content) throws IOException {
        Files.write(Paths.get(outDir, file), content.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void run() throws Exception {
        outDir = getOutDir();
        new File(outDir).mkdirs();
        fm = currentProgram.getFunctionManager();
        mem = currentProgram.getMemory();
        AddressFactory af = currentProgram.getAddressFactory();

        // 1. vtables.json（先补建函数再取名，遇非代码指针自然终止）
        StringBuilder vt = new StringBuilder("[\n");
        boolean firstV = true;
        for (Object[] v : VTABLES) {
            String tag = (String) v[0];
            long base = (Long) v[1];
            if (!firstV) vt.append(",\n");
            firstV = false;
            vt.append("  {\n    \"tag\": ").append(jesc(tag))
              .append(",\n    \"vtable\": \"0x").append(Long.toHexString(base)).append("\",\n    \"slots\": [\n");
            int valid = 0, created = 0, named = 0;
            boolean firstS = true;
            for (int i = 0; i < 512; i++) {
                Address sa = af.getAddress(String.format("0x%08x", base + i * 4L));
                long entry;
                try { entry = mem.getInt(sa) & 0xffffffffL; }
                catch (Exception e) { break; }
                if (!inCode(entry)) break;
                Function fn = fm.getFunctionAt(af.getAddress(String.format("0x%08x", entry)));
                if (fn == null) {
                    try {
                        disassemble(af.getAddress(String.format("0x%08x", entry)));
                        fn = createFunction(af.getAddress(String.format("0x%08x", entry)), null);
                        created++;
                    } catch (Exception e) { }
                }
                if (!firstS) vt.append(",\n");
                firstS = false;
                vt.append("      {\"slot\": ").append(i)
                  .append(", \"offset\": \"0x").append(Long.toHexString(i * 4L))
                  .append("\", \"target\": \"0x").append(Long.toHexString(entry)).append("\"")
                  .append(", \"name\": ").append(jesc(fn == null ? null : fn.getName()))
                  .append(", \"layer\": ").append(jesc(fn != null ? layerOf(fn) : layerOf(entry))).append("}");
                valid++;
                if (fn != null) named++;
            }
            vt.append("\n    ],\n    \"valid_slots\": ").append(valid)
              .append(", \"functions_created\": ").append(created)
              .append(", \"slots_named\": ").append(named).append("\n  }");
            println("vtable " + tag + ": " + valid + " slots (named " + named + ", created " + created + ")");
        }
        vt.append("\n]\n");
        write("vtables.json", vt.toString());

        // 2. callgraph.json（过滤 EXTERNAL 伪地址 + 统计真实边数 + 附 0x4cc130 virtual_callees）
        Map<Long, Set<Long>> edges = new LinkedHashMap<>();
        Map<Long, Function> nodes = new LinkedHashMap<>();
        Deque<long[]> queue = new ArrayDeque<>();
        Set<Long> visited = new HashSet<>();
        for (Object[] r : ROOTS) queue.add(new long[]{ (Long) r[1], 0L });
        while (!queue.isEmpty() && nodes.size() < 450) {
            long[] cur = queue.poll();
            long addr = cur[0], depth = cur[1];
            if (visited.contains(addr) || depth > 3) continue;
            visited.add(addr);
            Function f = fm.getFunctionAt(af.getAddress(String.format("0x%08x", addr)));
            if (f == null) continue;
            nodes.put(addr, f);
            Set<Long> callees = new TreeSet<>();
            try {
                for (Function c : f.getCalledFunctions(monitor)) {
                    long ca = c.getEntryPoint().getOffset();
                    if (!c.getEntryPoint().getAddressSpace().isMemorySpace() || !inCode(ca)) continue;
                    callees.add(ca);
                    if (!visited.contains(ca)) queue.add(new long[]{ ca, depth + 1 });
                }
            } catch (Exception e) { }
            edges.put(addr, callees);
            edgeTotal += callees.size();
        }

        StringBuilder cg = new StringBuilder("{\n  \"roots\": [");
        firstV = true;
        for (Object[] r : ROOTS) {
            if (!firstV) cg.append(", ");
            firstV = false;
            cg.append("\"0x").append(Long.toHexString((Long) r[1])).append("\"");
        }
        cg.append("],\n  \"depth\": 3,\n  \"edges_total\": ").append(edgeTotal).append(",\n  \"nodes\": [\n");
        firstV = true;
        for (Map.Entry<Long, Function> e : nodes.entrySet()) {
            long a = e.getKey(); Function f = e.getValue();
            if (!firstV) cg.append(",\n");
            firstV = false;
            StringBuilder callees = new StringBuilder("[");
            boolean firstC = true;
            for (long c : edges.getOrDefault(a, Collections.emptySet())) {
                if (!firstC) callees.append(", ");
                firstC = false;
                callees.append("\"0x").append(Long.toHexString(c)).append("\"");
            }
            callees.append("]");
            cg.append("    {\n      \"addr\": \"0x").append(Long.toHexString(a))
              .append("\",\n      \"name\": ").append(jesc(f.getName()))
              .append(",\n      \"size\": ").append(f.getBody().getNumAddresses())
              .append(",\n      \"layer\": ").append(jesc(layerOf(f)))
              .append(",\n      \"callees\": ").append(callees.toString());
            if (a == 0x4cc130L) {
                cg.append(",\n      \"virtual_callees\": [\n");
                boolean firstVC = true;
                for (int i = 0; i < CTRL_VT.length; i++) {
                    if (!firstVC) cg.append(",\n");
                    firstVC = false;
                    cg.append("        {\"offset\": \"0x").append(Long.toHexString(i * 4L))
                      .append("\", \"target\": \"0x").append(Long.toHexString(CTRL_VT[i])).append("\"}");
                }
                cg.append("\n      ]");
            }
            cg.append("\n    }");
        }
        cg.append("\n  ]\n}\n");
        write("callgraph.json", cg.toString());
        println("callgraph nodes: " + nodes.size() + " edges_total: " + edgeTotal);

        // 3. 可选本地反编译视图（仅 EXPORT_DECOMP=1 时启用）
        boolean exportDecomp = "1".equals(System.getenv("EXPORT_DECOMP"));
        if (exportDecomp) {
            new File(outDir, "functions").mkdirs();
            di = new DecompInterface();
            di.setOptions(new DecompileOptions());
            di.openProgram(currentProgram);
            String decompAllDir = System.getenv("DECOMP_ALL_DIR");
            for (Map.Entry<Long, Function> e : nodes.entrySet()) {
                long a = e.getKey(); Function f = e.getValue();
                String hex = String.format("%08x", a);
                String flat = hex.replaceFirst("^0+", "");
                File target = new File(outDir + "/functions", hex + "_" + f.getName() + ".c");
                File existing = (decompAllDir != null) ? new File(decompAllDir, "0x" + flat + ".c") : null;
                if (existing != null && existing.exists()) {
                    Files.copy(existing.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    reused++;
                } else {
                    try {
                        DecompileResults res = di.decompileFunction(f, 60, monitor);
                        String c = (res.getDecompiledFunction() != null) ? res.getDecompiledFunction().getC() : "// fail";
                        Files.write(target.toPath(), ("// " + f.getName() + " @ 0x" + hex + "\n\n" + c).getBytes(StandardCharsets.UTF_8));
                        exported++;
                    } catch (Exception ex) {
                        println("decompile fail 0x" + hex + ": " + ex.getMessage());
                    }
                }
            }
        }

        // 4. semantics.json & manifest.json
        String sem = "{\n" +
        "  \"note\": \"三层交叉验证已确认的语义。v2 修正: 0x475150=画三角形(render_dx), 0x5c7c80=运行时填充的图元绘制槽(0x474a90 按后端写 0x476620/0x47e080 系), +0x2ec=碰撞网格 cell 数组, 0x55d260=PlayPose/SetAction(param×0xac 查动作表), char+0x1a4 才是控制器指针, 0x4e8500=被剥空的调试日志桩(66 调用者)\",\n" +
        "  \"target\": {\"file\": \"Meteor.exe\", \"version\": \"9.07\", \"sha256_prefix\": \"baebb6d5\", \"format\": \"PE32 x86\"},\n" +
        "  \"objects\": {\n" +
        "    \"controller\": {\"vtable\": \"0x5aa6a8\", \"ctor\": \"0x4cabd0\", \"size\": 1320,\n" +
        "      \"fields\": {\"+0x10\":\"模型对象指针(char+0x65c, -0x65c=char基址)\",\"+0x60/+0x64\":\"前向/侧向输入\",\"+0x8c/90/94\":\"本帧表观速度(pos_new-pos_old)/dt, float, 同步到char+0x82c\",\"+0xac\":\"墙面法向约束(×-18)\",\"+0xb8\":\"陡坡滑动\",\"+0xc4\":\"主动移动加速度(wall_accel=800×normalized)\",\"+0xd0\":\"外部冲量向量(z含重力-882)\",\"+0xdc\":\"MoveState\",\"+0x348\":\"武器对象\",\"+0x34c\":\"锁定目标\",\"+0x35c\":\"可站立\",\"+0x360\":\"onGround\",\"+0x390/394/398\":\"积分器内部速度(integrator velocity)\",\"+0x39c\":\"墙面法线\",\"+0x3ac\":\"外部推力\",\"+0x3c8\":\"碰撞位\"},\n" +
        "      \"dual_velocity_note\": \"+0x390(积分器内部速度, 起跳/重力/阻力直接写) 与 +0x8c(本帧表观位移速度, 每帧由 (pos_new-pos_old)/dt 重算) 是两套字段, Golden Trace 必须同时记录\",\n" +
        "      \"key_methods\": {\"vt+0x04\":\"004cc130 每帧主分发器\",\"vt+0x108\":\"004cf5b0 跳跃(282/375)\",\"vt+0x80\":\"004cc840 空中蹬墙跳(180/260)\",\"vt+0x78\":\"004cccb0 跑墙进入+蹬离\",\"vt+0x84\":\"004ccc70 蹬墙状态→Pose映射\",\"vt+0xe4\":\"004cd200 跑墙物理(1.8s/0.1G)\",\"vt+0x114\":\"004cbf10 双击闪避执行器\",\"vt+0x180\":\"004cdd10 操作锁(=武器vt+0x3c, 11/12武器恒0)\",\"vt+0xfc\":\"004ceb50 三轴sweep碰撞\",\"vt+0x100\":\"004cf1e0 单轴sweep\"}},\n" +
        "    \"move_state\": {\"field\":\"controller+0xdc\",\"0\":\"空中\",\"1\":\"地面\",\"2\":\"跑墙\",\"3\":\"出招\",\"4\":\"受击\",\"5\":\"防御\",\"6\":\"双击闪避\",\"7\":\"死亡/关键帧\",\"8\":\"关键帧\",\"10\":\"调息/特殊态\",\"0xb\":\"倒地恢复\",\"exit_3\":\"weapon vt+0x38(0x4dd0a0) 动画完成 FUN_0055c300()==4\"},\n" +
        "    \"char\": {\"vtable\": \"0x5a9fe0\", \"vt+0x20\": \"0x4bb800 事件总线(51 case, 跳表0x4bbfe8)\", \"vt+0x44\": \"0x4f1d90 控制器getter\", \"+0x1a4\": \"控制器指针(char→controller)\", \"+0x254\": \"角色id\", \"+0x524\": \"待发事件位\", \"+0x82c/830/834\": \"本帧表观速度(float, 与ctrl+0x8c/90/94 同值)\"},\n" +
        "    \"global\": {\"vtable\": \"0x5a9068\", \"singleton\": \"DAT_006659b8\", \"getter\": \"0x487830\", \"+0x22ec\": \"属性表std::map(charId→host)\", \"+0x1dcc\": \"输入键值块\"},\n" +
        "    \"weapon\": {\"pool\": \"0x666300..0x666640 12个Meyers单例\", \"+0x14\": \"类型id 0..11\", \"vt+0x28\": \"四向闪避Pose\", \"vt+0x3c\": \"操作锁(恒0,唯飞轮0x4dfc70)\", \"vt+0x38\": \"出招完成判定\", \"item_db\": \"Meteor.res MTTM ← 0x4d2900\"},\n" +
        "    \"collision_grid\": {\"confirmed\": true, \"cell_array\": \"obj+0x2ec (每cell 0x58字节)\", \"dims\": \"nx/ny/nz @ +0x4a0/+0x4a4/+0x4a8, nx*ny @ +0x4ac\", \"world_aabb\": \"+0x1e0..+0x1f4\", \"hit_list\": \"+0x29c/+0x2a0\", \"query_fns\": [\"0x5644f0 最近点射线\", \"0x564760 布尔遮挡\", \"0x561c60 网格查询\", \"0x562dd0 网格构建\"]}\n" +
        "  },\n" +
        "  \"physics\": {\"gravity\": -882.0, \"jump_v0\": [282.0, 375.0], \"charge\": 0.11, \"jump_charge_note\": \"严格两档, 松键不截断vz, 无连续可变跳高\", \"wallrun\": {\"ray\": 16.0, \"accel\": 800.0, \"max_time\": 1.8, \"g_scale\": 0.1, \"damp\": -1.2, \"side_threshold\": 2.7}, \"air_walljump\": {\"ray\": 20.0, \"v\": [180.0, 260.0]}, \"drag\": {\"ground\": 10.0, \"air\": 0.1, \"linear\": \"v×drag×200×dt\", \"quadratic\": \"v²·drag·dt/600\"}, \"max_speed\": 600.0, \"slope\": 0.42, \"anti_tunnel\": \"dt|v|>6.0\", \"integrator\": \"semi-implicit Euler, dt=QPC 可变帧时间 上限0.2s\", \"fps_apex_table\": \"docs/04_engine_and_movement.md#5-帧率与跳跃高度耦合定量解析\"},\n" +
        "  \"dodge\": {\"standing\": \"164-175 按武器类分3组, 9-11帧/0.27-0.33s\", \"roll\": \"176前0.47s/177右/178左/179后 0.50s\", \"new_weapons\": \"501-512 9帧/0.27s\", \"source\": \"character.amb BANIM d_base 根位移\", \"spec\": \"docs/04_engine_and_movement.md#63-全-28-组闪避翻滚-d_base-根位移解析自-characteramb-banim\"},\n" +
        "  \"render_exclusion\": {\"layers\": \"render_dx=引用0x5c7c60..0x5c7d00 或位于 0x475000-0x476000; math=0x47ec40(Vector3::Normalize)/0x47ecf0(Length); stl_rt=0x401000-0x42d000 分配器/CRT; logic=其余\", \"note\": \"math/stl_rt 可直接映射宿主引擎数学库与标准集合\"},\n" +
        "  \"spec_doc\": \"docs/04_engine_and_movement.md\"\n" +
        "}\n";
        write("semantics.json", sem);

        String man = "{\n" +
        "  \"phase\": \"1 (v2 补丁版)\",\n" +
        "  \"program\": \"Meteor.exe 9.07\",\n" +
        "  \"export_time\": \"" + new Date().toString() + "\",\n" +
        "  \"vtables\": " + VTABLES.length + ",\n" +
        "  \"callgraph_nodes\": " + nodes.size() + ",\n" +
        "  \"callgraph_edges_total\": " + edgeTotal + ",\n" +
        "  \"functions_reused\": " + reused + ",\n" +
        "  \"functions_fresh_decompiled\": " + exported + ",\n" +
        "  \"files\": [\"vtables.json\", \"callgraph.json\", \"semantics.json\", \"manifest.json\"],\n" +
        "  \"v2_fixes\": [\"虚表槽位补建函数+自然终止\", \"ROOTS 补全核心虚调用目标(17虚槽/碰撞族/闪避族)\", \"0x4cc130 附 130 槽 virtual_callees 全解\", \"过滤 EXTERNAL 伪地址+真实边数\", \"四层打标(render_dx/math/stl_rt/logic)替换一刀切区间\", \"semantics/manifest 语义修正\"],\n" +
        "  \"blueprint_address_notes\": {\n" +
        "    \"0x55d260\": \"✓ 9.07 存在 = PlayPose/SetAction(按 param×0xac 查动作表切换当前动作), 非泛化管理器步进\",\n" +
        "    \"0x55d910\": \"✓ 9.07 存在 = 动画/模型步进(004cc130 每帧携 dt 调用)\",\n" +
        "    \"0x474a90\": \"✓ 渲染后端选择: 按 param_1==1/2 把 0x5c7c60..0x5c7cf8 填成 0x476620 系或 0x47e080 系实现\",\n" +
        "    \"0x475150\": \"✗ 不是裁剪/碰撞 = 画三角形(3顶点×24B, 经 0x4754f0 调 0x5c7c80 槽位画图元), 且无直接调用者 —— render_dx\",\n" +
        "    \"0x5c7c80\": \"图元绘制指针槽位(运行时由 0x474a90 填充), 无语义冲突\",\n" +
        "    \"+0x2ec\": \"✅ 已静态实锤 = 碰撞场景对象 3D 均匀网格 cell 数组基址(cell 0x58B, 维数 +0x4a0/4a4/4a8, AABB +0x1e0..1f4, 命中表 +0x29c/2a0)\",\n" +
        "    \"+0x1c4\": \"✓ = 输入采样槽位 (004cb5f0)\",\n" +
        "    \"+0x364\": \"global vt+0x364 = 暂停/校验查询, 非状态机帧\"\n" +
        "  }\n" +
        "}\n";
        write("manifest.json", man);

        println("=== Phase 1 v2 export done: vtables=" + VTABLES.length +
                " callgraph=" + nodes.size() + " edges=" + edgeTotal +
                " reused=" + reused + " fresh=" + exported + " ===");
    }
}
