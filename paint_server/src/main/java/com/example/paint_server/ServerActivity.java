package com.example.paint_server;

import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Server 第二頁：畫布 + 使用者列表 + 管理功能
public class ServerActivity extends AppCompatActivity {
    private static final int SERVER_PORT = 5000;

    // 準備好的顏色，使用者加入時依序拿一個「還沒人用」的
    private static final int[] COLORS = {
            Color.RED, Color.BLUE, 0xFF00A000 /*綠*/, 0xFFFF8C00 /*橘*/,
            0xFF8A2BE2 /*紫*/, Color.MAGENTA, 0xFF00CED1 /*青*/, 0xFF8B4513 /*咖啡*/
    };

    private TextView tvInfo;
    private TextView tvUserCount;
    private LinearLayout userList;
    private PaintView paintView;

    private ServerSocket serverSocket;
    private final List<ClientHandler> clients = new CopyOnWriteArrayList<>();   // 點名簿
    // 跑腿小幫手：按鈕按下去要做的網路工作交給它（主執行緒不能做網路的事）
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean closing = false;   // Server 是不是正在關閉

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());
        setContentView(R.layout.activity_server);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        tvInfo = findViewById(R.id.tvInfo);
        tvUserCount = findViewById(R.id.tvUserCount);
        userList = findViewById(R.id.userList);
        paintView = findViewById(R.id.paintView);
        Button btnClearAll = findViewById(R.id.btnClearAll);
        Button btnClose = findViewById(R.id.btnClose);

        String serverName = getIntent().getStringExtra("name");
        tvInfo.setText(serverName + "\nIP: " + getLocalIp() + "   Port: " + SERVER_PORT);

        btnClearAll.setOnClickListener(v -> worker.execute(this::clearAllStrokes));
        btnClose.setOnClickListener(v -> finish());   // 關掉這頁 → onDestroy 會把大家安全斷線

        refreshUserList();
        new Thread(this::runServer).start();   // 開一條新的 thread 來當「接待員」
    }

    // ===== 接待員：一直站在門口，來一位就派一位服務生 =====
    private void runServer() {
        try {
            serverSocket = new ServerSocket();
            serverSocket.setReuseAddress(true);   // 剛關掉馬上重開也能用同一個 Port
            serverSocket.bind(new InetSocketAddress(SERVER_PORT));
            while (true) {
                Socket socket = serverSocket.accept();
                ClientHandler handler = new ClientHandler(socket);
                clients.add(handler);
                new Thread(handler).start();
            }
        } catch (IOException e) {
            // serverSocket 被關掉（按關閉 Server）時會跑到這裡，這是正常的
            if (!closing) {
                runOnUiThread(() -> Toast.makeText(this,
                        "Server 啟動失敗：" + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }
    }

    // ===== 服務生：每位 Client 一位 =====
    class ClientHandler implements Runnable {
        final Socket socket;
        final String ip;
        private OutputStreamWriter writer;
        volatile String name = null;   // 收到 join 之後才知道名字；null 代表還沒正式加入
        int color;
        volatile boolean kicked = false;

        ClientHandler(Socket socket) {
            this.socket = socket;
            this.ip = socket.getInetAddress().getHostAddress();
        }

        @Override
        public void run() {
            try {
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                writer = new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8);

                String line;
                while ((line = reader.readLine()) != null) {
                    JSONObject obj = new JSONObject(line);
                    String type = obj.getString("type");

                    if (name == null) {
                        // 還沒報名字之前，只接受 join
                        if (!type.equals("join")) continue;
                        if (!handleJoin(obj.getString("name"))) break;   // 名字重複 → 結束服務
                        continue;
                    }

                    switch (type) {
                        case "stroke":      // 畫了一筆
                            Stroke s = new Stroke(obj.getString("id"), name, color,
                                    Stroke.pointsFromJson(obj.getJSONArray("points")));
                            paintView.addStroke(s);   // 1. 畫在 Server 的畫布上
                            broadcast(s.toJson());    // 2. 轉給所有人
                            break;
                        case "delete":      // 撤銷 / 橡皮擦：刪掉一筆
                            handleDelete(obj.getString("id"));
                            break;
                        case "clearMine":   // 清除自己的所有筆跡
                            clearUserStrokes(name);
                            break;
                    }
                }
            } catch (Exception e) {
                // 對方斷線、被踢、Server 關閉都會跑到這裡
                // 用 Exception 接住「所有」錯誤，這樣某一位 Client 出問題，也不會讓整個 Server 閃退
                e.printStackTrace();
            } finally {
                onLeave();   // 不管怎麼結束，最後一定要收拾
            }
        }

        // 處理加入；名字重複就回傳 false
        private boolean handleJoin(String wanted) throws JSONException {
            synchronized (clients) {   // 一次只讓一個人檢查名字 + 拿顏色，避免兩個人同時拿到同一個
                if (isNameTaken(wanted)) {
                    send(simpleJson("reject", "msg", "名字「" + wanted + "」已經有人使用，請換一個"));
                    return false;
                }
                color = pickColor();
                name = wanted;
            }

            // 1. 告訴他：你的顏色是這個
            JSONObject welcome = new JSONObject();
            welcome.put("type", "welcome");
            welcome.put("color", color);
            send(welcome.toString());

            // 2. 把畫布上已經有的筆跡都傳給他，新來的人才看得到之前畫的
            for (Stroke s : paintView.getStrokes()) {
                send(s.toJson());
            }

            // 3. 通知所有人有人進來了
            broadcast(simpleJson("notice", "msg", name + " 進入了畫布"));
            runOnUiThread(ServerActivity.this::refreshUserList);
            return true;
        }

        // 只能刪「自己畫的」那一筆
        private void handleDelete(String id) throws JSONException {
            for (Stroke s : paintView.getStrokes()) {
                if (s.id.equals(id) && s.owner.equals(name)) {
                    paintView.removeStroke(id);
                    broadcast(simpleJson("delete", "id", id));
                    return;
                }
            }
        }

        // 這位使用者離開（自己離開、被踢、斷線）時的收拾工作
        private void onLeave() {
            clients.remove(this);   // 從點名簿劃掉
            close();                // 掛斷電話
            if (name == null) return;   // 根本沒成功加入過（例如名字重複），不用宣布

            try {
                clearUserStrokes(name);   // 規定：使用者離開後要清除他所有的筆跡
                if (!closing) {
                    String text = kicked ? name + " 被踢出了" : name + " 離開了";
                    broadcast(simpleJson("notice", "msg", text));
                }
            } catch (JSONException e) {
                e.printStackTrace();
            }
            runOnUiThread(ServerActivity.this::refreshUserList);
        }

        // 把一行訊息傳給這位客人
        // synchronized：同一時間只能有一個執行緒在寫，避免兩行訊息黏在一起
        synchronized void send(String line) {
            if (writer == null) return;
            try {
                writer.write(line + "\n");
                writer.flush();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }

        void close() {
            try {
                socket.close();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }

    // ===== 管理功能 =====

    // 清除某位使用者的所有筆跡（使用者列表的「清除」、Client 的「清除所有」、離開時都用它）
    private void clearUserStrokes(String who) throws JSONException {
        paintView.removeStrokesOf(who);
        broadcast(simpleJson("clearUser", "name", who));
    }

    // 清除整張畫布
    private void clearAllStrokes() {
        try {
            paintView.clearAll();
            broadcast(new JSONObject().put("type", "clearAll").toString());
            broadcast(simpleJson("notice", "msg", "Server 清除了所有筆跡"));
        } catch (JSONException e) {
            e.printStackTrace();
        }
    }

    // 踢出某位使用者：先告訴他「你被踢了」，再掛斷；後面的收拾交給他的服務生 onLeave()
    private void kick(ClientHandler c) {
        try {
            c.kicked = true;
            c.send(new JSONObject().put("type", "kicked").toString());
        } catch (JSONException e) {
            e.printStackTrace();
        }
        c.close();
    }

    // 把一行訊息傳給所有「已經加入」的人
    private void broadcast(String line) {
        for (ClientHandler c : clients) {
            if (c.name != null) c.send(line);
        }
    }

    // 名字有沒有被別人用了
    private boolean isNameTaken(String wanted) {
        for (ClientHandler c : clients) {
            if (wanted.equals(c.name)) return true;
        }
        return false;
    }

    // 找一個還沒有人用的顏色；全部用完就隨機給一個
    private int pickColor() {
        for (int c : COLORS) {
            boolean used = false;
            for (ClientHandler h : clients) {
                if (h.name != null && h.color == c) used = true;
            }
            if (!used) return c;
        }
        Random r = new Random();
        return Color.rgb(r.nextInt(200), r.nextInt(200), r.nextInt(200));
    }

    // 做一個只有 type 和一個欄位的 JSON，例如 {"type":"notice","msg":"小明 進入了畫布"}
    private static String simpleJson(String type, String key, String value) throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("type", type);
        obj.put(key, value);
        return obj.toString();
    }

    // ===== 使用者列表（只能在主執行緒呼叫） =====
    private void refreshUserList() {
        userList.removeAllViews();   // 先全部清掉，再一個一個重新放上去
        int count = 0;
        for (ClientHandler c : clients) {
            if (c.name == null) continue;
            count++;
            View row = getLayoutInflater().inflate(R.layout.item_user, userList, false);
            row.findViewById(R.id.viewColor).setBackgroundColor(c.color);
            ((TextView) row.findViewById(R.id.tvName)).setText(c.name);
            ((TextView) row.findViewById(R.id.tvIp)).setText(c.ip);
            row.findViewById(R.id.btnClear).setOnClickListener(v -> worker.execute(() -> {
                try {
                    clearUserStrokes(c.name);
                    broadcast(simpleJson("notice", "msg", "Server 清除了 " + c.name + " 的筆跡"));
                } catch (JSONException e) {
                    e.printStackTrace();
                }
            }));
            row.findViewById(R.id.btnKick).setOnClickListener(v -> worker.execute(() -> kick(c)));
            userList.addView(row);
        }
        tvUserCount.setText("使用者列表（" + count + " 人）");
    }

    // 找出這支手機的 IPv4 位址（跟聊天室一樣）
    private String getLocalIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (!addr.isLoopbackAddress() && addr instanceof Inet4Address) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (SocketException e) {
            e.printStackTrace();
        }
        return "unknown";
    }

    // ===== Server 關閉：通知大家、鎖門、把每個人的電話掛掉 =====
    @Override
    protected void onDestroy() {
        super.onDestroy();
        closing = true;
        worker.shutdown();
        new Thread(() -> {
            try {
                broadcast(new JSONObject().put("type", "serverClose").toString());
            } catch (JSONException e) {
                e.printStackTrace();
            }
            try {
                if (serverSocket != null) serverSocket.close();   // 鎖門，不再接新客人
            } catch (IOException e) {
                e.printStackTrace();
            }
            for (ClientHandler c : clients) {
                c.close();   // 每位客人都掛斷
            }
        }).start();
    }
}
