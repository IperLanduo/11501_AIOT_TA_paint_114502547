package com.example.online_paint;

import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.ScrollView;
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
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Client 第二頁：畫布 + 撤銷 / 橡皮擦 / 清除所有 + 通知欄
public class PaintActivity extends AppCompatActivity implements PaintView.Listener {

    private PaintView paintView;
    private TextView tvInfo;
    private TextView tvNotice;
    private ScrollView svNotice;
    private Button btnEraser;

    private String myName;
    private String ip;
    private int port;

    private Socket socket;
    private volatile OutputStreamWriter writer;
    // 送信小幫手：所有「傳訊息給 Server」的工作都交給它排隊去做（主執行緒不能做網路的事）
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private volatile boolean leaving = false;   // 是不是已經要離開這頁了
    private boolean eraserMode = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());
        setContentView(R.layout.activity_paint);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        paintView = findViewById(R.id.paintView);
        tvInfo = findViewById(R.id.tvInfo);
        tvNotice = findViewById(R.id.tvNotice);
        svNotice = findViewById(R.id.svNotice);
        btnEraser = findViewById(R.id.btnEraser);
        Button btnUndo = findViewById(R.id.btnUndo);
        Button btnClear = findViewById(R.id.btnClear);
        Button btnLeave = findViewById(R.id.btnLeave);

        myName = getIntent().getStringExtra("name");
        ip = getIntent().getStringExtra("ip");
        port = getIntent().getIntExtra("port", 5000);
        tvInfo.setText(myName + "（連線中...）");

        paintView.setListener(this);   // 畫完一筆、橡皮擦點一下時，通知這個 Activity

        // 撤銷：刪掉「自己最後畫的那一筆」
        btnUndo.setOnClickListener(v -> {
            Stroke last = paintView.findLastStrokeOf(myName);
            if (last == null) {
                Toast.makeText(this, "沒有可以撤銷的筆跡", Toast.LENGTH_SHORT).show();
            } else {
                sendDelete(last.id);
            }
        });

        // 橡皮擦：切換模式。橡皮擦模式下，點一下自己的筆跡就整筆刪掉
        btnEraser.setOnClickListener(v -> {
            eraserMode = !eraserMode;
            paintView.setEraserMode(eraserMode);
            btnEraser.setText(eraserMode ? "畫筆" : "橡皮擦");
            if (eraserMode) {
                Toast.makeText(this, "點一下自己的筆跡就會整筆刪除", Toast.LENGTH_SHORT).show();
            }
        });

        // 清除所有：清掉自己畫的全部筆跡
        btnClear.setOnClickListener(v -> {
            try {
                send(new JSONObject().put("type", "clearMine").toString());
            } catch (JSONException e) {
                e.printStackTrace();
            }
        });

        // 離開：關掉這頁，回到連線畫面（onDestroy 會掛斷電話）
        btnLeave.setOnClickListener(v -> {
            leaving = true;
            finish();
        });

        new Thread(this::connectAndListen).start();   // 連線、收訊息都在新的 thread
    }

    // ===== 連線，然後一直聽 Server 說話 =====
    private void connectAndListen() {
        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(ip, port), 3000);   // 最多等 3 秒
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            writer = new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8);

            // 一連上就先報名字
            JSONObject join = new JSONObject();
            join.put("type", "join");
            join.put("name", myName);
            send(join.toString());

            String line;
            while ((line = reader.readLine()) != null) {
                handleMessage(new JSONObject(line));
            }
            // readLine() 回傳 null：Server 那邊把電話掛了
            goBack("伺服器已關閉，已斷線");
        } catch (Exception e) {   // 接住所有錯誤，出問題就安全地回到連線畫面，不要閃退
            goBack("連線中斷：" + e.getMessage());
        }
    }

    // 依照訊息種類做事（這裡是在網路的 thread，不是主執行緒）
    private void handleMessage(JSONObject obj) throws JSONException {
        String type = obj.getString("type");
        switch (type) {
            case "welcome":     // Server 告訴我：你的顏色是這個
                int color = obj.getInt("color");
                paintView.setMyColor(color);
                paintView.setTouchEnabled(true);   // 拿到顏色後才可以開始畫
                runOnUiThread(() -> {
                    tvInfo.setText("我是 " + myName + "（這是我的顏色）");
                    tvInfo.setTextColor(color);
                });
                break;
            case "reject":      // 名字重複
                goBack(obj.getString("msg"));
                break;
            case "stroke":      // 有人畫了一筆（包含自己）
                paintView.addStroke(Stroke.fromJson(obj));
                break;
            case "delete":      // 有一筆被刪掉了
                paintView.removeStroke(obj.getString("id"));
                break;
            case "clearUser":   // 某人的筆跡全部清掉
                paintView.removeStrokesOf(obj.getString("name"));
                break;
            case "clearAll":    // 整張畫布清掉
                paintView.clearAll();
                break;
            case "notice":      // 通知：進入、離開、踢出...
                addNotice(obj.getString("msg"));
                break;
            case "kicked":      // 我被踢出了
                goBack("你被 Server 踢出了");
                break;
            case "serverClose": // Server 要關了
                goBack("伺服器已關閉，已斷線");
                break;
        }
    }

    // ===== PaintView 通知我們的事 =====

    // 手指放開，一筆畫完了 → 傳給 Server（Server 會再轉回來給所有人，包含自己）
    @Override
    public void onStrokeFinished(List<float[]> points) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "stroke");
            obj.put("id", myName + "-" + UUID.randomUUID());   // 隨機產生一個不會重複的編號
            obj.put("points", Stroke.pointsToJson(points));
            send(obj.toString());
        } catch (JSONException e) {
            e.printStackTrace();
        }
    }

    // 橡皮擦模式下點了一下 → 找附近「自己的」那一筆，叫 Server 刪掉
    @Override
    public void onEraseAt(float x, float y) {
        Stroke s = paintView.findStrokeNear(x, y, myName);
        if (s != null) sendDelete(s.id);
    }

    // ===== 小工具 =====

    private void sendDelete(String id) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "delete");
            obj.put("id", id);
            send(obj.toString());
        } catch (JSONException e) {
            e.printStackTrace();
        }
    }

    // 把一行訊息交給送信小幫手去傳
    private void send(String line) {
        if (sender.isShutdown()) return;
        sender.execute(() -> {
            try {
                if (writer == null) return;
                writer.write(line + "\n");
                writer.flush();
            } catch (IOException e) {
                e.printStackTrace();
            }
        });
    }

    // 在通知欄加一行，並捲到最下面
    private void addNotice(String text) {
        runOnUiThread(() -> {
            tvNotice.append(text + "\n");
            svNotice.post(() -> svNotice.fullScroll(View.FOCUS_DOWN));
        });
    }

    // 安全地回到連線畫面：顯示原因，然後關掉這頁
    private void goBack(String reason) {
        if (leaving) return;   // 已經在離開了（例如自己按離開），就不用再做一次
        leaving = true;
        runOnUiThread(() -> {
            Toast.makeText(this, reason, Toast.LENGTH_LONG).show();
            finish();   // 關掉畫布頁，就會回到第一頁（連線畫面）
        });
    }

    // 這頁被關掉時：掛斷電話。Server 那邊的 readLine() 會收到 null，知道我離開了
    @Override
    protected void onDestroy() {
        super.onDestroy();
        leaving = true;
        sender.shutdown();
        new Thread(() -> {
            try {
                if (socket != null) socket.close();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }).start();
    }
}
