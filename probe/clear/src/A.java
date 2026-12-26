package com.ouor.probe.clear;
public class A extends android.app.Activity { public void onCreate(android.os.Bundle b){ super.onCreate(b);
 try { android.app.WallpaperManager.getInstance(this).clear(3); android.util.Log.i("ProbeClear","ok"); } catch (Exception e) { android.util.Log.e("ProbeClear","fail",e); } finish(); } }
