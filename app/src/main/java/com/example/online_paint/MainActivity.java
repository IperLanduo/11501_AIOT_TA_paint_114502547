package com.example.online_paint;

import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

// Client 第一頁：輸入名稱、IP、Port
public class MainActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());
        setContentView(R.layout.activity_main);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        EditText etName = findViewById(R.id.etName);
        EditText etIp = findViewById(R.id.etIp);
        EditText etPort = findViewById(R.id.etPort);
        Button btnJoin = findViewById(R.id.btnJoin);

        btnJoin.setOnClickListener(v -> {
            String name = etName.getText().toString().trim();
            String ip = etIp.getText().toString().trim();
            String portText = etPort.getText().toString().trim();

            // 檢查有沒有亂填
            if (name.isEmpty() || ip.isEmpty() || portText.isEmpty()) {
                Toast.makeText(this, "名稱、IP、Port 都要填", Toast.LENGTH_SHORT).show();
                return;
            }
            int port;
            try {
                port = Integer.parseInt(portText);
            } catch (NumberFormatException e) {
                Toast.makeText(this, "Port 要是數字", Toast.LENGTH_SHORT).show();
                return;
            }

            Intent intent = new Intent(MainActivity.this, PaintActivity.class);
            intent.putExtra("name", name);
            intent.putExtra("ip", ip);
            intent.putExtra("port", port);
            startActivity(intent);
        });
    }
}
