package com.example.online_paint;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

// 「一筆」：從手指按下到放開，中間畫出來的那條線
public class Stroke {
    public final String id;             // 這一筆的編號（每一筆都不一樣，刪除時靠它找）
    public final String owner;          // 誰畫的
    public final int color;             // 什麼顏色
    public final List<float[]> points;  // 經過的每一個點，float[]{x, y}，x、y 都是 0~1 的比例

    public Stroke(String id, String owner, int color, List<float[]> points) {
        this.id = id;
        this.owner = owner;
        this.color = color;
        this.points = points;
    }

    // 打包成一行 JSON，例如：
    // {"type":"stroke","id":"小明-xxx","name":"小明","color":-65536,"points":[[0.1,0.2],[0.12,0.25]]}
    public String toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("type", "stroke");
        obj.put("id", id);
        obj.put("name", owner);
        obj.put("color", color);
        obj.put("points", pointsToJson(points));
        return obj.toString();
    }

    // 從一行 JSON 拆回一個 Stroke
    public static Stroke fromJson(JSONObject obj) throws JSONException {
        return new Stroke(
                obj.getString("id"),
                obj.getString("name"),
                obj.getInt("color"),
                pointsFromJson(obj.getJSONArray("points")));
    }

    // 很多個點 → JSON 陣列 [[x,y],[x,y],...]
    public static JSONArray pointsToJson(List<float[]> points) throws JSONException {
        JSONArray arr = new JSONArray();
        for (float[] p : points) {
            JSONArray xy = new JSONArray();
            // 只留小數點後 4 位，訊息比較短
            xy.put(Math.round(p[0] * 10000) / 10000.0);
            xy.put(Math.round(p[1] * 10000) / 10000.0);
            arr.put(xy);
        }
        return arr;
    }

    // JSON 陣列 [[x,y],[x,y],...] → 很多個點
    public static List<float[]> pointsFromJson(JSONArray arr) throws JSONException {
        List<float[]> points = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONArray xy = arr.getJSONArray(i);
            points.add(new float[]{(float) xy.getDouble(0), (float) xy.getDouble(1)});
        }
        return points;
    }
}
