import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;

/**
 * 船長畫畫遊戲 - 客戶端 (Java 17+)。執行: java Client
 *
 * 客戶端用到的設計模式 (伺服器端的 Strategy / Factory / Command / Composite 見 Server.java):
 *   Observer  : EventBus + setupSubscriptions()  各元件訂閱伺服器事件
 *   Command   : 按鈕的 ActionListener / MouseListener 把操作變成指令物件，只送出指令字串給伺服器
 *   Composite : Swing 元件樹 (Card 內含 JLabel、按鈕、其他 Card…)，以及 pathOf() 把多條線段合成一個路徑
 */
public class Client extends JFrame {
    // ---- 配色 ----
    static final Color BG = new Color(0xE9EEF5), INK = new Color(0x2F6FDB), GHOST = new Color(0xD3D8E0);
    static final Color GREEN = new Color(0x27AE60), RED = new Color(0xE74C3C), ORANGE = new Color(0xF39C12),
            BLUE = new Color(0x2E86DE), PURPLE = new Color(0x8E44AD), DARK = new Color(0x2D3436);

    static Font f(int size, boolean bold) { return new Font("SansSerif", bold ? Font.BOLD : Font.PLAIN, size); }

    // ---- 狀態 ----
    PrintWriter out;
    String role = "LOBBY";
    boolean host;
    final List<double[]> segs = new ArrayList<>();
    List<double[]> target = new ArrayList<>();
    double penX = -1, penY = -1;
    int[] votes = new int[4];   // 上 下 左 右
    int hint = -1, dragSeg = -1;

    // ---- 元件 ----
    final JTextArea log = new JTextArea();
    final JTextField chatInput = new JTextField(), guessInput = new JTextField();
    final JLabel roomLabel = lbl("尚未加入房間", 13, false), countLabel = lbl("人數: 0", 14, true),
            timeLabel = lbl("時間: --:--", 14, true), roleBadge = lbl("大廳", 16, true),
            goalLabel = lbl("", 16, true), vecLabel = lbl("向量合成中：-", 14, true), hintLabel = lbl("等待船長指示…", 15, true);
    final JProgressBar accBar = new JProgressBar(0, 100);
    final PaintCanvas canvas = new PaintCanvas();
    final ClockPanel capClock = new ClockPanel(true), crewClock = new ClockPanel(false);
    final CardLayout modeCards = new CardLayout();
    final JPanel modePanel = new JPanel(modeCards);
    final JPanel dpad = new JPanel(new GridLayout(2, 3, 6, 6));
    RButton startBtn;

    static JLabel lbl(String t, int size, boolean bold) {
        JLabel l = new JLabel(t); l.setFont(f(size, bold)); l.setForeground(DARK); return l;
    }

    // ================= 小工具元件 =================
    static class RButton extends JButton {
        final Color base;
        RButton(String t, Color c) {
            super(t); base = c;
            setContentAreaFilled(false); setBorderPainted(false); setFocusPainted(false); setFocusable(false);
            setForeground(Color.WHITE); setFont(f(15, true)); setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(getModel().isPressed() ? base.darker() : base);
            g.fillRoundRect(0, 0, getWidth(), getHeight(), 18, 18);
            g.dispose();
            super.paintComponent(g0);
        }
    }

    static class Card extends JPanel {
        Card(LayoutManager l) { super(l); setOpaque(false); setBorder(new EmptyBorder(10, 12, 14, 14)); }
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(0, 0, 0, 22)); g.fillRoundRect(2, 4, getWidth() - 4, getHeight() - 4, 26, 26);
            g.setColor(Color.WHITE); g.fillRoundRect(0, 0, getWidth() - 4, getHeight() - 4, 26, 26);
        }
    }

    static String hourText(int h) {
        return switch (h) {
            case 12 -> "正上方"; case 1 -> "右上 (偏上)"; case 2 -> "右上 (偏右)"; case 3 -> "正右方";
            case 4 -> "右下 (偏右)"; case 5 -> "右下 (偏下)"; case 6 -> "正下方"; case 7 -> "左下 (偏下)";
            case 8 -> "左下 (偏左)"; case 9 -> "正左方"; case 10 -> "左上 (偏左)"; case 11 -> "左上 (偏上)"; default -> "";
        };
    }

    // ================= 時鐘羅盤 =================
    class ClockPanel extends JPanel {
        final boolean interactive; int sel = -1;
        ClockPanel(boolean interactive) {
            this.interactive = interactive;
            setOpaque(false); setPreferredSize(new Dimension(240, 240));
            if (!interactive) return;
            MouseAdapter m = new MouseAdapter() {
                public void mousePressed(MouseEvent e) { pick(e, true); }
                public void mouseDragged(MouseEvent e) { pick(e, false); }
            };
            addMouseListener(m); addMouseMotionListener(m);
        }
        void pick(MouseEvent e, boolean click) {
            double dx = e.getX() - getWidth() / 2.0, dy = e.getY() - getHeight() / 2.0;
            if (Math.hypot(dx, dy) < 30) { if (click && sel > 0) send("HINT " + sel); return; }
            int h = (int) Math.round(((Math.toDegrees(Math.atan2(dy, dx)) + 90 + 360) % 360) / 30) % 12;
            sel = h == 0 ? 12 : h; repaint();
        }
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2, R = Math.min(w, h) / 2 - 4;
            g.setPaint(new GradientPaint(0, 0, new Color(0x1E9E62), 0, h, new Color(0x0E5A39)));
            g.fillOval(cx - R, cy - R, 2 * R, 2 * R);
            g.setColor(new Color(0xF4FBF7)); g.fillOval(cx - R + 12, cy - R + 12, 2 * R - 24, 2 * R - 24);
            for (int i = 0; i < 60; i++) { // 刻度
                double a = Math.toRadians(i * 6);
                int len = i % 5 == 0 ? 8 : 4, r1 = R - 14, r2 = r1 - len;
                g.setColor(new Color(0x9BB8A8)); g.setStroke(new BasicStroke(1.2f));
                g.drawLine((int) (cx + r1 * Math.cos(a)), (int) (cy + r1 * Math.sin(a)), (int) (cx + r2 * Math.cos(a)), (int) (cy + r2 * Math.sin(a)));
            }
            if (sel > 0) { // 指針
                double a = Math.toRadians(sel % 12 * 30 - 90);
                g.setColor(ORANGE); g.setStroke(new BasicStroke(6, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawLine(cx, cy, (int) (cx + (R - 56) * Math.cos(a)), (int) (cy + (R - 56) * Math.sin(a)));
            }
            g.setFont(f(17, true));
            FontMetrics fm = g.getFontMetrics();
            for (int hr = 1; hr <= 12; hr++) {
                double a = Math.toRadians(hr % 12 * 30 - 90);
                int x = (int) (cx + (R - 34) * Math.cos(a)), y = (int) (cy + (R - 34) * Math.sin(a));
                if (hr == sel) { g.setColor(ORANGE); g.fillOval(x - 15, y - 15, 30, 30); g.setColor(Color.WHITE); }
                else g.setColor(DARK);
                String s = String.valueOf(hr);
                g.drawString(s, x - fm.stringWidth(s) / 2, y + fm.getAscent() / 2 - 2);
            }
            g.setFont(f(11, true)); g.setColor(new Color(0x5C7A6B)); // 上右下左
            String[] dirs = {"上", "右", "下", "左"};
            for (int k = 0; k < 4; k++) {
                double a = Math.toRadians(k * 90 - 90);
                int x = (int) (cx + (R - 62) * Math.cos(a)), y = (int) (cy + (R - 62) * Math.sin(a));
                g.drawString(dirs[k], x - 5, y + 4);
            }
            if (interactive) {
                g.setColor(sel > 0 ? RED : Color.GRAY); g.fillOval(cx - 26, cy - 26, 52, 52);
                g.setColor(Color.WHITE); g.setFont(f(13, true));
                g.drawString("送出", cx - 14, cy + 5);
            } else { g.setColor(DARK); g.fillOval(cx - 6, cy - 6, 12, 12); }
        }
    }

    // ================= 畫布 =================
    // [Composite] 把一整串線段 (整張圖) 組合成單一 Path2D，畫布只呼叫一次 g.draw()，不用管有幾條線。
    static Path2D pathOf(List<double[]> list, double sc) {
        Path2D p = new Path2D.Double();
        for (double[] s : list) {
            p.moveTo(s[0] * sc, s[1] * sc);
            if (s[4] >= 0) p.quadTo(s[4] * sc, s[5] * sc, s[2] * sc, s[3] * sc); else p.lineTo(s[2] * sc, s[3] * sc);
        }
        return p;
    }
    static double[] mid(double[] s) {
        if (s[4] >= 0) return new double[]{0.25 * s[0] + 0.5 * s[4] + 0.25 * s[2], 0.25 * s[1] + 0.5 * s[5] + 0.25 * s[3]};
        return new double[]{(s[0] + s[2]) / 2, (s[1] + s[3]) / 2};
    }

    class PaintCanvas extends JPanel {
        PaintCanvas() {
            setOpaque(false); setPreferredSize(new Dimension(520, 520));
            MouseAdapter m = new MouseAdapter() {
                public void mousePressed(MouseEvent e) {
                    if (!role.equals("CAPTAIN")) return;
                    double[] g = geo(); dragSeg = -1;
                    double x = (e.getX() - g[0]) / g[2], y = (e.getY() - g[1]) / g[2];
                    for (int i = 0; i < segs.size(); i++) {
                        double[] mp = mid(segs.get(i));
                        if (Math.hypot(mp[0] - x, mp[1] - y) < 25) dragSeg = i;
                    }
                }
                public void mouseDragged(MouseEvent e) {
                    if (dragSeg < 0) return;
                    double[] g = geo();
                    send("ARC " + dragSeg + " " + (e.getX() - g[0]) / g[2] + " " + (e.getY() - g[1]) / g[2]);
                }
                public void mouseReleased(MouseEvent e) { dragSeg = -1; }
            };
            addMouseListener(m); addMouseMotionListener(m);
        }
        double[] geo() { // ox, oy, scale
            int side = Math.min(getWidth() - 4, getHeight() - 4) - 24;
            return new double[]{(getWidth() - 4 - side) / 2.0, (getHeight() - 4 - side) / 2.0, side / 600.0};
        }
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            g.setColor(new Color(0, 0, 0, 22)); g.fillRoundRect(2, 4, w - 4, h - 4, 26, 26);
            g.setColor(Color.WHITE); g.fillRoundRect(0, 0, w - 4, h - 4, 26, 26);
            double[] geo = geo(); double sc = geo[2];
            g.translate(geo[0], geo[1]);
            g.setColor(new Color(0xEEF1F6)); g.setStroke(new BasicStroke(1));
            for (int i = 0; i <= 6; i++) { int p = (int) (i * 100 * sc); g.drawLine(p, 0, p, (int) (600 * sc)); g.drawLine(0, p, (int) (600 * sc), p); }
            g.setStroke(new BasicStroke((float) (12 * sc), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(GHOST); g.draw(pathOf(target, sc));            // 目標淡影 (船長 / 結算後)
            g.setStroke(new BasicStroke(4.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(INK); g.draw(pathOf(segs, sc));
            if (role.equals("CAPTAIN")) for (double[] s : segs) {  // 圓弧把手
                double[] mp = mid(s);
                int x = (int) (mp[0] * sc), y = (int) (mp[1] * sc);
                g.setColor(Color.WHITE); g.fillOval(x - 8, y - 8, 16, 16);
                g.setColor(ORANGE); g.setStroke(new BasicStroke(3)); g.drawOval(x - 8, y - 8, 16, 16);
            }
            if (penX >= 0) {
                int x = (int) (penX * sc), y = (int) (penY * sc);
                if (hint > 0) { // 船長指示箭頭
                    double a = Math.toRadians(hint % 12 * 30 - 90);
                    int x2 = (int) (x + 70 * Math.cos(a)), y2 = (int) (y + 70 * Math.sin(a));
                    g.setColor(new Color(231, 76, 60, 190)); g.setStroke(new BasicStroke(4, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g.drawLine(x, y, x2, y2);
                    for (int s = -1; s <= 1; s += 2) {
                        double b = a + Math.PI + s * 0.45;
                        g.drawLine(x2, y2, (int) (x2 + 14 * Math.cos(b)), (int) (y2 + 14 * Math.sin(b)));
                    }
                }
                g.setColor(new Color(231, 76, 60, 70)); g.fillOval(x - 16, y - 16, 32, 32);
                g.setColor(RED); g.fillOval(x - 8, y - 8, 16, 16);
                g.setColor(Color.WHITE); g.setStroke(new BasicStroke(2)); g.drawOval(x - 8, y - 8, 16, 16);
            }
        }
    }

    // ================= 網路 =================
    void send(String m) { if (out != null) out.println(m); }

    String vectorText() {
        int u = votes[0], d = votes[1], l = votes[2], r = votes[3];
        StringBuilder sb = new StringBuilder("向量合成中：");
        if (r > 0) sb.append(r).append("人→ "); if (l > 0) sb.append(l).append("人← ");
        if (u > 0) sb.append(u).append("人↑ "); if (d > 0) sb.append(d).append("人↓ ");
        int x = r - l, y = d - u;
        if (x == 0 && y == 0) return sb + (u + d + l + r == 0 ? "無人按鍵" : "互相抵銷，原地不動");
        String[] names = {"右", "右下", "下", "左下", "左", "左上", "上", "右上"};
        int idx = ((int) Math.round(Math.atan2(y, x) / (Math.PI / 4)) % 8 + 8) % 8;
        return sb + "→ " + names[idx] + "方";
    }

    void applyRole(String r) {
        role = r;
        boolean cap = r.equals("CAPTAIN");
        roleBadge.setText(cap ? "[船長] 發號施令中" : "[船員] 待命移動");
        roleBadge.setForeground(cap ? new Color(0x1E8449) : BLUE);
        modeCards.show(modePanel, cap ? "CAP" : "CREW");
        dpad.setVisible(!cap);
        goalLabel.setText(cap ? "" : "目標：？？？ 一起猜猜看");
        hint = -1; hintLabel.setText("等待船長指示…"); capClock.sel = -1; crewClock.sel = -1;
        log.append(cap ? "你是船長：用右邊時鐘發號，船員看不到目標圖案。\n" : "你是船員：按方向鍵移動，並猜出答案！\n");
        revalidate(); repaint();
    }

    // =====================================================================
    // [Observer 觀察者模式] 事件匯流排
    // 伺服器傳來的每一種訊息 (PEN、SEG、VOTES、CHAT...) 是一種「事件」。
    // 各個介面元件向匯流排「訂閱」自己關心的事件，事件到來時匯流排通知所有訂閱者，
    // 網路接收端不需要知道有哪些元件、各元件也不需要知道網路細節。
    // =====================================================================
    static class EventBus {
        private final Map<String, List<Consumer<String>>> subs = new HashMap<>();
        void subscribe(String type, Consumer<String> observer) { subs.computeIfAbsent(type, k -> new ArrayList<>()).add(observer); }
        void publish(String line) {
            String[] p = line.split(" ", 2);
            String arg = p.length > 1 ? p[1] : "";
            for (Consumer<String> o : subs.getOrDefault(p[0], List.of())) o.accept(arg);   // 通知所有訂閱者
        }
    }
    final EventBus bus = new EventBus();

    /** 網路執行緒收到一行訊息 → 發佈到匯流排 */
    void onMessage(String line) {
        bus.publish(line);
        log.setCaretPosition(log.getDocument().getLength());
    }

    /** 各元件在這裡訂閱自己關心的事件 (Observer 的 attach) */
    void setupSubscriptions() {
        bus.subscribe("ROOM", a -> { host = a.contains("HOST"); roomLabel.setText("房間 " + a.split(" ")[0] + (host ? " (房主)" : "")); startBtn.setVisible(host); });
        bus.subscribe("COUNT", a -> countLabel.setText("人數: " + a));
        bus.subscribe("RESET", a -> { segs.clear(); target = new ArrayList<>(); hint = -1; penX = -1; accBar.setValue(0); canvas.repaint(); });
        bus.subscribe("ROLE", this::applyRole);
        bus.subscribe("GOAL", a -> goalLabel.setText("今日目標：" + a + "（共用畫布）"));
        bus.subscribe("TARGET", a -> {
            target = new ArrayList<>();
            for (String l : a.split(";")) {
                if (l.isBlank()) continue;
                String[] s = l.split(","); double[] v = new double[6];
                for (int k = 0; k < 6; k++) v[k] = Double.parseDouble(s[k]);
                target.add(v);
            }
            canvas.repaint();
        });
        bus.subscribe("SEG", a -> {                       // 畫布訂閱: 線段更新
            String[] s = a.split(" "); int i = Integer.parseInt(s[0]); double[] v = new double[6];
            for (int k = 0; k < 6; k++) v[k] = Double.parseDouble(s[k + 1]);
            while (segs.size() <= i) segs.add(v);
            segs.set(i, v);
            canvas.repaint();
        });
        bus.subscribe("PEN", a -> { String[] s = a.split(" "); penX = Double.parseDouble(s[0]); penY = Double.parseDouble(s[1]); canvas.repaint(); });
        bus.subscribe("VOTES", a -> {                     // 向量標籤訂閱: 票數更新
            String[] s = a.split(" ");
            for (int k = 0; k < 4; k++) votes[k] = Integer.parseInt(s[k]);
            vecLabel.setText(vectorText());
        });
        bus.subscribe("HINT", a -> {                      // 畫布與船員時鐘都訂閱: 船長發號
            hint = Integer.parseInt(a); crewClock.sel = hint;
            hintLabel.setText("船長指示：" + hint + " 點鐘 (" + hourText(hint) + ")");
            crewClock.repaint(); canvas.repaint();
        });
        bus.subscribe("TIME", a -> { int t = Integer.parseInt(a); timeLabel.setText(String.format("時間: %d:%02d", t / 60, t % 60)); });
        bus.subscribe("ACC", a -> { int v = Integer.parseInt(a); accBar.setValue(v); accBar.setString("畫作相似度 " + v + "%"); });
        bus.subscribe("CHAT", a -> log.append(a + "\n"));
        bus.subscribe("INFO", a -> log.append("【系統】" + a + "\n"));
        bus.subscribe("RESULT", a -> {
            String[] s = a.split("\\|");
            String head = s[0].equals("WIN") ? "猜中了！" + s[2] + " 答對！" : s[2].equals("TIMEOUT") ? "時間到，沒有人猜中" : "船長結束了本局";
            String msg = head + "\n答案：" + s[1] + "\n畫作相似度：" + s[3] + "%\n用時：" + s[4] + " 秒";
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this, msg, "本局結算", JOptionPane.INFORMATION_MESSAGE));
        });
    }

    // ================= 版面 =================
    RButton dirButton(String text, String dir, Color c) {
        RButton b = new RButton(text, c);
        b.setFont(f(26, true));
        b.addMouseListener(new MouseAdapter() {
            public void mousePressed(MouseEvent e) { send("DIR " + dir); }
            public void mouseReleased(MouseEvent e) { send("DIR N"); }
        });
        return b;
    }

    void styleField(JTextField t) {
        t.setFont(f(14, false));
        t.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(0xD0D7E2), 1, true), new EmptyBorder(6, 8, 6, 8)));
    }

    Client() {
        super("船長畫畫");
        setupSubscriptions();   // Observer: 各元件先訂閱，之後事件到來才會被通知
        String ip = JOptionPane.showInputDialog(this, "伺服器 IP", "localhost");
        String name = JOptionPane.showInputDialog(this, "你的名字", "玩家");
        if (ip == null || name == null) System.exit(0);
        try {
            Socket s = new Socket(ip, 5000);
            out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), "UTF-8"), true);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            new Thread(() -> {
                try { String l; while ((l = in.readLine()) != null) { String m = l; SwingUtilities.invokeLater(() -> onMessage(m)); } }
                catch (IOException ignored) {}
            }).start();
        } catch (IOException e) { JOptionPane.showMessageDialog(this, "連線失敗"); System.exit(1); }
        send("NAME " + name);

        getContentPane().setBackground(BG);
        setLayout(new BorderLayout(12, 12));
        ((JComponent) getContentPane()).setBorder(new EmptyBorder(12, 12, 12, 12));

        // ---- 頂部 ----
        // [Composite] Swing 元件樹: top (Card) 是組合節點，裡面的 JLabel / RButton 是葉節點，
        // 加進 JFrame 後整棵樹用同一種方式 (paint / layout) 處理。
        // [Command] 每個 addActionListener 就是一個 Command 物件: 按下 → send(指令字串)，真正的執行在伺服器 CommandFactory。
        RButton create = new RButton("建立房間", BLUE), join = new RButton("加入房間", PURPLE);
        startBtn = new RButton("開始遊戲", GREEN); startBtn.setVisible(false);
        create.addActionListener(e -> send("CREATE"));
        join.addActionListener(e -> { String c = JOptionPane.showInputDialog(this, "房間代碼"); if (c != null) send("JOIN " + c); });
        startBtn.addActionListener(e -> send("START"));
        for (RButton b : new RButton[]{create, join, startBtn}) b.setPreferredSize(new Dimension(96, 34));
        Card top = new Card(new FlowLayout(FlowLayout.LEFT, 14, 4));
        JLabel title = lbl("船長畫畫", 20, true); title.setForeground(new Color(0x1B4F9C));
        top.add(title); top.add(roleBadge); top.add(countLabel); top.add(timeLabel); top.add(roomLabel);
        top.add(create); top.add(join); top.add(startBtn);
        add(top, BorderLayout.NORTH);

        // ---- 中央 ----
        JPanel center = new JPanel(new BorderLayout(10, 10)); center.setOpaque(false);
        goalLabel.setBorder(new EmptyBorder(0, 6, 0, 0));
        center.add(goalLabel, BorderLayout.NORTH);
        center.add(canvas, BorderLayout.CENTER);

        dpad.setOpaque(false); dpad.setPreferredSize(new Dimension(210, 130));
        dpad.add(new JLabel()); dpad.add(dirButton("▲", "U", ORANGE)); dpad.add(new JLabel());
        dpad.add(dirButton("◀", "L", RED)); dpad.add(dirButton("▼", "D", BLUE)); dpad.add(dirButton("▶", "R", GREEN));
        dpad.setVisible(false);

        accBar.setStringPainted(true); accBar.setString("畫作相似度 0%"); accBar.setFont(f(13, true));
        JPanel info = new Card(new GridLayout(3, 1, 0, 6));
        vecLabel.setFont(f(14, true));
        info.add(vecLabel); info.add(accBar); info.add(lbl("提示：方向鍵 / 滑鼠按住 ▲▼◀▶ 投票，船長的時鐘 12 點=上、3 點=右", 12, false));
        JPanel south = new JPanel(new BorderLayout(12, 0)); south.setOpaque(false);
        south.add(dpad, BorderLayout.WEST); south.add(info, BorderLayout.CENTER);
        center.add(south, BorderLayout.SOUTH);
        add(center, BorderLayout.CENTER);

        // ---- 右側 ----
        // 船長: 時鐘羅盤 + 固定指令
        // [Command] 開始 / 停止 / 結束本局 三個按鈕各自封裝成一個 Command (送出 CMD START / CMD STOP / CMD FINISH)
        Card capCard = new Card(new BorderLayout(0, 8));
        capCard.add(lbl("船長決策：選時鐘方向，按中央「送出」", 13, true), BorderLayout.NORTH);
        capCard.add(capClock, BorderLayout.CENTER);
        JPanel cmds = new JPanel(new GridLayout(1, 3, 6, 0)); cmds.setOpaque(false);
        RButton go = new RButton("▶ 開始", GREEN), stop = new RButton("■ 停止", RED), fin = new RButton("結束本局", PURPLE);
        go.addActionListener(e -> send("CMD START")); stop.addActionListener(e -> send("CMD STOP")); fin.addActionListener(e -> send("CMD FINISH"));
        cmds.add(go); cmds.add(stop); cmds.add(fin); cmds.setPreferredSize(new Dimension(100, 38));
        capCard.add(cmds, BorderLayout.SOUTH);

        // 船員: 船命指令 + 提交答案
        Card crewCard = new Card(new BorderLayout(0, 8));
        crewCard.add(lbl("船命指令", 13, true), BorderLayout.NORTH);
        JPanel cc = new JPanel(new BorderLayout(0, 6)); cc.setOpaque(false);
        cc.add(crewClock, BorderLayout.CENTER); cc.add(hintLabel, BorderLayout.SOUTH);
        crewCard.add(cc, BorderLayout.CENTER);
        JPanel guessRow = new JPanel(new BorderLayout(6, 0)); guessRow.setOpaque(false);
        styleField(guessInput);
        RButton submit = new RButton("提交答案", ORANGE); submit.setPreferredSize(new Dimension(96, 34));
        ActionListener doGuess = e -> { if (!guessInput.getText().isBlank()) send("GUESS " + guessInput.getText()); guessInput.setText(""); };
        guessInput.addActionListener(doGuess); submit.addActionListener(doGuess);
        guessRow.add(guessInput, BorderLayout.CENTER); guessRow.add(submit, BorderLayout.EAST);
        crewCard.add(guessRow, BorderLayout.SOUTH);

        Card lobby = new Card(new BorderLayout());
        lobby.add(lbl("<html>建立或加入房間後，<br>由房主開始遊戲</html>", 15, true), BorderLayout.CENTER);
        modePanel.setOpaque(false);
        modePanel.add(lobby, "LOBBY"); modePanel.add(capCard, "CAP"); modePanel.add(crewCard, "CREW");
        modePanel.setPreferredSize(new Dimension(320, 380));

        // 聊天 + 符號
        log.setEditable(false); log.setLineWrap(true); log.setWrapStyleWord(true); log.setFont(f(13, false));
        JScrollPane sp = new JScrollPane(log); sp.setBorder(null);
        styleField(chatInput);
        chatInput.addActionListener(e -> { if (!chatInput.getText().isBlank()) send("CHAT " + chatInput.getText()); chatInput.setText(""); });
        JPanel sym = new JPanel(new GridLayout(1, 5, 4, 0)); sym.setOpaque(false);
        for (String t : new String[]{"✔", "✖", "?", "OK", "快點"}) {
            RButton b = new RButton(t, new Color(0x636E72)); b.setFont(f(13, true));
            b.addActionListener(e -> send("CHAT " + t)); sym.add(b);
        }
        sym.setPreferredSize(new Dimension(100, 30));
        Card chat = new Card(new BorderLayout(0, 6));
        chat.add(lbl("船員通訊與符號溝通", 13, true), BorderLayout.NORTH);
        chat.add(sp, BorderLayout.CENTER);
        JPanel chatBottom = new JPanel(new BorderLayout(0, 6)); chatBottom.setOpaque(false);
        chatBottom.add(sym, BorderLayout.NORTH); chatBottom.add(chatInput, BorderLayout.SOUTH);
        chat.add(chatBottom, BorderLayout.SOUTH);

        JPanel east = new JPanel(new BorderLayout(0, 12)); east.setOpaque(false);
        east.add(modePanel, BorderLayout.NORTH); east.add(chat, BorderLayout.CENTER);
        east.setPreferredSize(new Dimension(330, 600));
        add(east, BorderLayout.EAST);
        modeCards.show(modePanel, "LOBBY");

        // 鍵盤方向鍵 (船員)
        Set<Integer> held = new HashSet<>();
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(e -> {
            if (!role.equals("CREW") || e.getComponent() instanceof JTextComponent) return false;
            String d = switch (e.getKeyCode()) { case KeyEvent.VK_UP -> "U"; case KeyEvent.VK_DOWN -> "D";
                case KeyEvent.VK_LEFT -> "L"; case KeyEvent.VK_RIGHT -> "R"; default -> null; };
            if (d == null) return false;
            if (e.getID() == KeyEvent.KEY_PRESSED && held.add(e.getKeyCode())) send("DIR " + d);
            else if (e.getID() == KeyEvent.KEY_RELEASED) { held.remove(e.getKeyCode()); send("DIR N"); }
            return true;
        });

        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(1180, 800); setMinimumSize(new Dimension(1000, 720));
        setLocationRelativeTo(null); setVisible(true);
    }

    public static void main(String[] a) { SwingUtilities.invokeLater(Client::new); }
}
