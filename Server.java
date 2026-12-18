import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;

/**
 * 船長畫畫遊戲 - 伺服器 (Java 17+)。執行: java Server
 *
 * 使用到的設計模式:
 *   Composite : Part / Segment / Group      圖案 = 群組 + 線段 的樹狀結構
 *   Strategy  : MoveStrategy / ScoreStrategy 筆的移動演算法、相似度評分演算法可抽換
 *   Factory   : ShapeFactory / CommandFactory 產生答案圖案、依指令名稱產生 Command
 *   Command   : Command 介面                 每個網路訊息封裝成一個可執行的物件
 *   Observer  : RoomObserver (Conn、RoomLogger) 房間事件發生時通知所有觀察者
 */
public class Server {
    static final int PORT = 5000, TOTAL_SECONDS = 360, MAX_WRONG = 3;
    static final double SPEED = 5;
    static final Map<String, Room> rooms = new ConcurrentHashMap<>();

    // =====================================================================
    // [Composite 組合模式]
    // Part 是「元件」介面：葉節點 (Segment 單一線段) 與組合節點 (Group 群組)
    // 都實作它，所以呼叫端可以用同一種方式處理「一條線」或「整張圖」。
    // 例如：房子(Group) = 牆(Group) + 屋頂(Group) + 屋樑(Group)，
    //       牆(Group) = 三條 Segment。
    // =====================================================================
    interface Part {
        void addTo(Path2D path, double sc);   // 把自己加進繪圖路徑 (組合節點會遞迴呼叫子節點)
        int count();                          // 線段總數
        void collect(List<Segment> out);      // 攤平成線段清單
    }

    /** Composite 的 Leaf (葉節點): 一條直線，或帶控制點的二次曲線 */
    static class Segment implements Part {
        double x0, y0, x1, y1, cx = -1, cy = -1;   // cx < 0 代表直線
        Segment(double x0, double y0, double x1, double y1) { this.x0 = x0; this.y0 = y0; this.x1 = x1; this.y1 = y1; }
        Segment curve(double cx, double cy) { this.cx = cx; this.cy = cy; return this; }
        public void addTo(Path2D p, double sc) {
            p.moveTo(x0 * sc, y0 * sc);
            if (cx >= 0) p.quadTo(cx * sc, cy * sc, x1 * sc, y1 * sc); else p.lineTo(x1 * sc, y1 * sc);
        }
        public int count() { return 1; }
        public void collect(List<Segment> out) { out.add(this); }
    }

    /** Composite 的 Composite (組合節點): 內含多個 Part，可以是 Segment 也可以是別的 Group */
    static class Group implements Part {
        final String name; final List<Part> kids = new ArrayList<>();
        Group(String name) { this.name = name; }
        Group add(Part p) { kids.add(p); return this; }
        public void addTo(Path2D p, double sc) { for (Part k : kids) k.addTo(p, sc); }          // 遞迴
        public int count() { int n = 0; for (Part k : kids) n += k.count(); return n; }          // 遞迴
        public void collect(List<Segment> out) { for (Part k : kids) k.collect(out); }           // 遞迴
    }

    static Path2D pathOf(Part p, double sc) { Path2D path = new Path2D.Double(); p.addTo(path, sc); return path; }

    /** 一個答案: 名稱 + 別名 + 圖案 (Composite 樹的根) */
    record Shape(String name, String[] alias, Group parts) {
        List<Segment> segments() { List<Segment> l = new ArrayList<>(); parts.collect(l); return l; }
    }

    // =====================================================================
    // [Factory 工廠模式] ShapeFactory
    // 呼叫端只要給 id，不需要知道圖案怎麼用 Group/Segment 一層層組出來。
    // 新增答案只要在這裡加一個 case，不用改其他程式。
    // =====================================================================
    static class ShapeFactory {
        static final List<String> IDS = List.of("house", "star", "heart", "diamond");

        static Shape random() { return create(IDS.get(new Random().nextInt(IDS.size()))); }

        static Shape create(String id) {
            return switch (id) {
                case "house" -> new Shape("房子", new String[]{"房子", "家", "屋子", "小屋", "house", "home"},
                    new Group("房子")
                        .add(new Group("牆").add(new Segment(400, 250, 400, 400)).add(new Segment(400, 400, 200, 400)).add(new Segment(200, 400, 200, 250)))
                        .add(new Group("屋頂").add(new Segment(200, 250, 300, 150)).add(new Segment(300, 150, 400, 250)))
                        .add(new Group("屋樑").add(new Segment(400, 250, 200, 250))));
                case "star" -> new Shape("星星", new String[]{"星星", "星", "五角星", "star"},
                    new Group("星星").add(new Group("星芒")
                        .add(new Segment(300, 100, 380, 300)).add(new Segment(380, 300, 180, 190)).add(new Segment(180, 190, 420, 190))
                        .add(new Segment(420, 190, 220, 300)).add(new Segment(220, 300, 300, 100))));
                case "heart" -> new Shape("愛心", new String[]{"愛心", "心", "心形", "心型", "愛", "heart"},
                    new Group("愛心")
                        .add(new Group("左半").add(new Segment(300, 480, 130, 260)).add(new Segment(130, 260, 300, 240).curve(130, 120)))
                        .add(new Group("右半").add(new Segment(300, 240, 470, 260).curve(470, 120)).add(new Segment(470, 260, 300, 480))));
                case "diamond" -> new Shape("鑽石", new String[]{"鑽石", "菱形", "寶石", "diamond"},
                    new Group("鑽石")
                        .add(new Group("右半").add(new Segment(300, 150, 420, 300)).add(new Segment(420, 300, 300, 450)))
                        .add(new Group("左半").add(new Segment(300, 450, 180, 300)).add(new Segment(180, 300, 300, 150))));
                default -> throw new IllegalArgumentException("unknown shape " + id);
            };
        }
    }

    // =====================================================================
    // [Strategy 策略模式] 筆的移動演算法
    // Room 只依賴 MoveStrategy 介面，演算法可以在遊戲中途抽換 (房主輸入 /mode xxx)。
    // =====================================================================
    interface MoveStrategy {
        /** 輸入四個方向的票數與船員數，回傳這一個 tick 筆的位移 {dx, dy} */
        double[] velocity(int up, int down, int left, int right, int crew);
    }

    /** 策略 A (預設): 向量平均 —— 所有人的方向相加，意見越分歧走得越慢 */
    static class VoteAverageMove implements MoveStrategy {
        public double[] velocity(int u, int d, int l, int r, int n) {
            return new double[]{(double) (r - l) / n * SPEED, (double) (d - u) / n * SPEED};
        }
    }

    /** 策略 B (簡單模式): 多數決 —— 只往得票最多的方向走，速度固定 */
    static class MajorityMove implements MoveStrategy {
        public double[] velocity(int u, int d, int l, int r, int n) {
            int max = Math.max(Math.max(u, d), Math.max(l, r));
            if (max == 0) return new double[]{0, 0};
            if (max == r) return new double[]{SPEED, 0};
            if (max == l) return new double[]{-SPEED, 0};
            if (max == u) return new double[]{0, -SPEED};
            return new double[]{0, SPEED};
        }
    }

    // [Strategy 策略模式] 相似度評分演算法
    interface ScoreStrategy { int score(Part target, Part drawn); }

    /** 策略: 把兩張圖轉成 100x100 點陣，算重疊比例 IoU (0~100) */
    static class IoUScore implements ScoreStrategy {
        public int score(Part target, Part drawn) {
            if (drawn.count() == 0) return 0;
            BufferedImage a = render(target), b = render(drawn);
            int inter = 0, uni = 0;
            for (int x = 0; x < 100; x++) for (int y = 0; y < 100; y++) {
                boolean p = a.getRaster().getSample(x, y, 0) < 128, q = b.getRaster().getSample(x, y, 0) < 128;
                if (p && q) inter++;
                if (p || q) uni++;
            }
            return uni == 0 ? 0 : 100 * inter / uni;
        }
        static BufferedImage render(Part part) {
            BufferedImage im = new BufferedImage(100, 100, BufferedImage.TYPE_BYTE_GRAY);
            Graphics2D g = im.createGraphics();
            g.setColor(Color.WHITE); g.fillRect(0, 0, 100, 100);
            g.setColor(Color.BLACK); g.setStroke(new BasicStroke(5));
            g.draw(pathOf(part, 100.0 / 600));       // Composite: 一次畫出整棵樹
            g.dispose();
            return im;
        }
    }

    /** 建議人數: 找出平均方向誤差 < 8 度的最小總人數 (含船長) */
    static int recommend(List<Segment> lines) {
        for (int crew = 2; crew <= 15; crew++) {
            double sum = 0;
            for (Segment s : lines) {
                double th = Math.atan2(s.y1 - s.y0, s.x1 - s.x0), best = Math.PI;
                for (int ax = -crew; ax <= crew; ax++)
                    for (int by = -crew; by <= crew; by++) {
                        if ((ax == 0 && by == 0) || Math.abs(ax) + Math.abs(by) > crew) continue;
                        double d = Math.abs(Math.atan2(by, ax) - th);
                        if (d > Math.PI) d = 2 * Math.PI - d;
                        best = Math.min(best, d);
                    }
                sum += best;
            }
            if (Math.toDegrees(sum / lines.size()) < 8) return crew + 1;
        }
        return 16;
    }

    static String norm(String s) { return s.trim().toLowerCase().replaceAll("[\\s\u3000]", ""); }

    // =====================================================================
    // [Observer 觀察者模式]
    // Room 是 Subject (被觀察者)，維護 observers 清單；發生事件時 broadcast() 通知所有觀察者。
    // 觀察者有兩種: Conn (把事件轉送給玩家) 與 RoomLogger (把重要事件印在伺服器主控台)。
    // 玩家加入 / 離開就是 attach / detach，Room 完全不需要知道觀察者是誰。
    // =====================================================================
    interface RoomObserver { void onEvent(String message); }

    /** 觀察者 #2: 伺服器日誌 */
    static class RoomLogger implements RoomObserver {
        final String code;
        RoomLogger(String code) { this.code = code; }
        public void onEvent(String m) { if (m.startsWith("INFO") || m.startsWith("RESULT")) System.out.println("[房間 " + code + "] " + m); }
    }

    static class Room {
        final String code;
        final List<Conn> members = new CopyOnWriteArrayList<>();
        final List<RoomObserver> observers = new CopyOnWriteArrayList<>();   // Observer: 觀察者清單
        Conn host, captain; boolean running, drawing;
        Shape shape; long startAt; int tickCount; double px, py;
        final List<Segment> segs = new ArrayList<>();
        Group canvasGroup = new Group("畫布");                 // Composite: 玩家畫出來的整張圖
        final Map<Conn, Integer> wrong = new HashMap<>();
        MoveStrategy moveStrategy = new VoteAverageMove();     // Strategy: 可抽換
        final ScoreStrategy scorer = new IoUScore();           // Strategy: 可抽換

        Room(String c) { code = c; observers.add(new RoomLogger(c)); }

        // Observer: 訂閱 / 取消訂閱
        void attach(Conn c) { members.add(c); observers.add(c); }
        void detach(Conn c) { members.remove(c); observers.remove(c); }
        // Observer: 通知所有觀察者
        void broadcast(String m) { for (RoomObserver o : observers) o.onEvent(m); }

        /** Strategy: 房主在遊戲外切換移動演算法 */
        void setMode(String mode) {
            if (mode.equals("majority")) { moveStrategy = new MajorityMove(); broadcast("INFO 移動模式：多數決 (只往得票最多的方向)"); }
            else { moveStrategy = new VoteAverageMove(); broadcast("INFO 移動模式：向量平均 (所有人方向相加)"); }
        }

        synchronized void start() {
            if (running) { host.send("INFO 遊戲進行中"); return; }
            if (members.size() < 3) { host.send("INFO 至少需要 3 人 (1 船長 + 2 船員)"); return; }
            shape = ShapeFactory.random();                      // Factory: 產生答案圖案
            captain = members.get(new Random().nextInt(members.size()));
            segs.clear(); canvasGroup = new Group("畫布"); wrong.clear();
            Segment first = shape.segments().get(0);
            px = first.x0; py = first.y0;
            drawing = false; running = true; startAt = System.currentTimeMillis(); tickCount = 0;
            broadcast("RESET");
            for (Conn c : members) { c.dx = c.dy = 0; c.send("ROLE " + (c == captain ? "CAPTAIN" : "CREW")); }
            captain.send("GOAL " + shape.name());
            captain.send("TARGET " + encodeTarget());
            broadcast("INFO 遊戲開始！船長是 " + captain.name + "。此圖建議人數 " + recommend(shape.segments())
                    + " 人 (目前 " + members.size() + " 人)，限時 " + TOTAL_SECONDS + " 秒");
        }

        String encodeTarget() {
            StringBuilder sb = new StringBuilder();
            for (Segment s : shape.segments())
                sb.append((int) s.x0).append(',').append((int) s.y0).append(',').append((int) s.x1).append(',')
                  .append((int) s.y1).append(',').append((int) s.cx).append(',').append((int) s.cy).append(';');
            return sb.toString();
        }

        boolean correct(String text) {
            String g = norm(text);
            for (String a : shape.alias()) if (norm(a).equals(g)) return true;
            return false;
        }

        /** 船長的訊息不得含答案 */
        boolean leaks(String text) {
            if (shape == null || !running) return false;
            String t = norm(text);
            for (String a : shape.alias()) if (a.length() >= 2 && t.contains(norm(a))) return true;
            return false;
        }

        synchronized void guess(Conn c, String text) {
            if (!running || c == captain) return;
            int w = wrong.getOrDefault(c, 0);
            if (w >= MAX_WRONG) { c.send("INFO 你的猜題次數用完了"); return; }
            if (correct(text)) {
                broadcast("CHAT " + c.name + " 猜：「" + text + "」 ✔");
                end(true, c.name);
            } else {
                wrong.put(c, w + 1);
                broadcast("CHAT " + c.name + " 猜：「" + text + "」 ✖");
                c.send("INFO 答錯了，還剩 " + (MAX_WRONG - w - 1) + " 次機會");
            }
        }

        void end(boolean win, String who) {
            running = false; drawing = false;
            long used = (System.currentTimeMillis() - startAt) / 1000;
            broadcast("TARGET " + encodeTarget());
            broadcast("RESULT " + (win ? "WIN" : "LOSE") + "|" + shape.name() + "|" + who + "|"
                    + scorer.score(shape.parts(), canvasGroup) + "|" + used);
        }

        synchronized void command(Conn c, String cmd) {
            if (!running || c != captain) return;
            switch (cmd) {
                case "START" -> {
                    if (drawing) return;
                    Segment s = new Segment(px, py, px, py);
                    segs.add(s); canvasGroup.add(s);            // Composite: 新線段加入畫布群組
                    drawing = true; broadcast("INFO ▶ 船長：開始！");
                }
                case "STOP" -> {
                    if (!drawing) return;
                    drawing = false; broadcast("INFO ■ 船長：停！");
                }
                case "FINISH" -> end(false, "-");
            }
        }

        synchronized void arc(Conn c, int i, double mx, double my) {
            if (!running || c != captain || drawing || i < 0 || i >= segs.size()) return;
            Segment s = segs.get(i);
            s.cx = 2 * mx - (s.x0 + s.x1) / 2;   // 讓曲線通過船長拖到的中點
            s.cy = 2 * my - (s.y0 + s.y1) / 2;
            broadcast(segMsg(i));
        }

        String segMsg(int i) {
            Segment s = segs.get(i);
            return String.format("SEG %d %.1f %.1f %.1f %.1f %.1f %.1f", i, s.x0, s.y0, s.x1, s.y1, s.cx, s.cy);
        }

        synchronized void tick() {
            if (!running) return;
            tickCount++;
            int n = 0, u = 0, d = 0, l = 0, r = 0;
            for (Conn c : members) {
                if (c == captain) continue;
                n++;
                if (c.dy < 0) u++; else if (c.dy > 0) d++;
                if (c.dx < 0) l++; else if (c.dx > 0) r++;
            }
            if (drawing && n > 0) {
                double[] v = moveStrategy.velocity(u, d, l, r, n);   // Strategy: 不管是哪種演算法，呼叫方式都一樣
                px = Math.max(0, Math.min(600, px + v[0]));
                py = Math.max(0, Math.min(600, py + v[1]));
                Segment s = segs.get(segs.size() - 1);
                s.x1 = px; s.y1 = py;
                broadcast(segMsg(segs.size() - 1));
            }
            broadcast(String.format("PEN %.1f %.1f", px, py));
            broadcast("VOTES " + u + " " + d + " " + l + " " + r);
            if (tickCount % 20 == 0) {
                long left = TOTAL_SECONDS - (System.currentTimeMillis() - startAt) / 1000;
                broadcast("TIME " + Math.max(0, left));
                broadcast("ACC " + scorer.score(shape.parts(), canvasGroup));
                if (left <= 0) end(false, "TIMEOUT");
            }
        }
    }

    // =====================================================================
    // [Command 命令模式]
    // 把「一個請求」封裝成物件。網路收到的每一行 (如 "CMD START"、"GUESS 愛心")
    // 都對應到一個 Command，Conn 不需要寫一大串 switch，也不用知道每個指令怎麼做。
    // 要新增指令，只要在 CommandFactory 註冊一個新的 Command 即可。
    // =====================================================================
    interface Command { void execute(Conn sender, String arg); }

    // =====================================================================
    // [Factory 工廠模式] CommandFactory
    // 依指令名稱產生對應的 Command 物件；不認識的名稱回傳「什麼都不做」的 Command (Null Object)。
    // =====================================================================
    static class CommandFactory {
        private static final Map<String, Command> REGISTRY = new HashMap<>();

        static Command create(String name) { return REGISTRY.getOrDefault(name, (c, a) -> {}); }
        private static void register(String name, Command cmd) { REGISTRY.put(name, cmd); }

        static {
            register("NAME", (c, a) -> c.name = a);
            register("CREATE", (c, a) -> {
                String code; do code = String.valueOf((int) (Math.random() * 9000 + 1000)); while (rooms.containsKey(code));
                Room r = new Room(code); r.host = c; rooms.put(code, r); c.join(r);
            });
            register("JOIN", (c, a) -> {
                Room r = rooms.get(a.trim());
                if (r == null) c.send("INFO 找不到房間"); else if (r.running) c.send("INFO 遊戲進行中"); else c.join(r);
            });
            register("START", (c, a) -> { if (c.room != null && c.room.host == c) c.room.start(); });
            register("CHAT", (c, a) -> {
                if (c.room == null) return;
                if (a.startsWith("/mode ") && c.room.host == c && !c.room.running) { c.room.setMode(a.substring(6).trim()); return; }
                if (c.room.captain == c && c.room.leaks(a)) { c.send("INFO 船長不能直接說出答案！"); return; }
                c.room.broadcast("CHAT " + c.name + ": " + a);
            });
            register("GUESS", (c, a) -> { if (c.room != null) c.room.guess(c, a); });
            register("DIR", (c, a) -> {
                c.dx = c.dy = 0;
                switch (a) { case "U" -> c.dy = -1; case "D" -> c.dy = 1; case "L" -> c.dx = -1; case "R" -> c.dx = 1; default -> {} }
            });
            register("CMD", (c, a) -> { if (c.room != null) c.room.command(c, a); });          // 船長: START / STOP / FINISH
            register("HINT", (c, a) -> { if (c.room != null && c.room.captain == c) c.room.broadcast("HINT " + a); });
            register("ARC", (c, a) -> {                                                         // 船長: 拉圓弧
                if (c.room == null) return;
                String[] f = a.split(" ");
                c.room.arc(c, Integer.parseInt(f[0]), Double.parseDouble(f[1]), Double.parseDouble(f[2]));
            });
        }
    }

    // =====================================================================
    // 連線: 同時是 Observer (實作 RoomObserver，Room 有事件就呼叫 onEvent 轉給玩家)
    //       也是 Command 的呼叫者 (Invoker)
    // =====================================================================
    static class Conn extends Thread implements RoomObserver {
        final Socket s; PrintWriter out; String name = "玩家" + (int) (Math.random() * 900 + 100);
        Room room; volatile int dx, dy;

        Conn(Socket s) { this.s = s; }

        void send(String m) { synchronized (out) { out.println(m); } }

        /** Observer: 房間廣播時被呼叫，把訊息送給這位玩家 */
        public void onEvent(String m) { send(m); }

        public void run() {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"))) {
                out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), "UTF-8"), true);
                String line;
                while ((line = in.readLine()) != null) handle(line);
            } catch (IOException ignored) {
            } finally {
                if (room != null) {
                    room.detach(this);                                   // Observer: 取消訂閱
                    room.broadcast("COUNT " + room.members.size());
                    room.broadcast("INFO " + name + " 離開了");
                }
            }
        }

        void join(Room r) {
            room = r; r.attach(this);                                    // Observer: 訂閱房間事件
            send("ROOM " + r.code + (r.host == this ? " HOST" : ""));
            r.broadcast("COUNT " + r.members.size());
            r.broadcast("INFO " + name + " 加入房間 (" + r.members.size() + " 人)");
        }

        /** Command: 解析訊息 → 由 Factory 取得 Command → execute */
        void handle(String line) {
            String[] p = line.split(" ", 2);
            String arg = p.length > 1 ? p[1] : "";
            try { CommandFactory.create(p[0]).execute(this, arg); }
            catch (RuntimeException e) { /* 忽略格式錯誤的訊息 */ }
        }
    }

    public static void main(String[] a) throws Exception {
        System.setProperty("java.awt.headless", "true");
        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor();
        ex.scheduleAtFixedRate(() -> { for (Room r : rooms.values()) r.tick(); }, 0, 50, TimeUnit.MILLISECONDS);
        ServerSocket ss = new ServerSocket(PORT);
        System.out.println("Server on " + PORT);
        while (true) new Conn(ss.accept()).start();
    }
}
