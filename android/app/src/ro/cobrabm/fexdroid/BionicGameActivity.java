package ro.cobrabm.fexdroid;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.*;
import java.util.regex.*;

/** Only the Bionic APK uses this activity.
 * No Xvfb, FEXDroid bridge, rootfs or Linux/glibc Vulkan loader.
 * Keeps the existing gamepad overlay, virtual graffiti and fullscreen modes.
 */
public final class BionicGameActivity extends Activity implements SurfaceHolder.Callback {
 @Override protected void attachBaseContext(android.content.Context base){super.attachBaseContext(AppLanguage.attach(base));}

 private FrameLayout frame;
 private SurfaceView surface;
 private TextView status;
 private TouchControllerOverlay controller;
 private BionicPlayerMenu menu;
 private boolean restarting,edgeGesture,swipeConsumed;
 private float edgeX,edgeY;
 private android.app.AlertDialog graffitiGuideDialog;
 private PadBridge pad;
 private InputChannel input;
 private MotionSensors motion;
 private AudioBridge audio;
 private final Handler main=new Handler(Looper.getMainLooper());
 private final ExecutorService worker=Executors.newSingleThreadExecutor();
 private volatile Process game;
 private boolean destroyed,started,failed;
 private String files,base,screenMode;
 private volatile long lastFrames=-1;
 private float lastObservedRefresh=-1;
 /** Download/InFamousSecondSonAndroidPort/iss-latest.log: the running game's output, readable in
  * the Files app and over adb for crash reports (iss-previous.log holds the run before). Falls back
  * to the app's external files directory when shared storage is not writable. */
 static File sharedLogDir(android.content.Context c){
  File dir=new File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),"InFamousSecondSonAndroidPort");
  if(!dir.isDirectory()&&!dir.mkdirs()){File ext=c.getExternalFilesDir(null);dir=ext!=null?ext:c.getFilesDir();}
  return dir;
 }
 private File sharedLogFile(){return new File(sharedLogDir(this),"iss-latest.log");}
 private Writer sharedLog(){
  try{
   File latest=sharedLogFile(),previous=new File(latest.getParentFile(),"iss-previous.log");
   if(latest.isFile()){previous.delete();latest.renameTo(previous);}
   return new BufferedWriter(new OutputStreamWriter(new FileOutputStream(latest),StandardCharsets.UTF_8));
  }catch(Exception e){record("Shared log unavailable: "+e.getMessage());return new StringWriter();}
 }
 private synchronized void record(String line){
  try(FileOutputStream f=new FileOutputStream(new File(files,"iss.log"),true)){
   f.write(("[Bionic] "+line+"\n").getBytes(StandardCharsets.UTF_8));
  }catch(Exception ignored){}
 }
 @Override public void onCreate(Bundle saved){
  super.onCreate(saved);
  getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  applyFullscreen();
  files=getFilesDir().getPath();base=files+"/issport";
  screenMode=BionicVideoSettings.gameDisplayMode(getSharedPreferences("iss",0));
  try{FramegenSettings.write(this);BionicPerformanceSettings.write(this);}catch(IOException e){record(e.toString());}
  new File(base,"framegen.stats").delete();
  try(FileOutputStream out=new FileOutputStream(new File(files,"iss.log"),true)){
   out.write("InFamousSecondSonAndroidPort 0.3 · Android Bionic\n".getBytes(StandardCharsets.UTF_8));
  }catch(Exception ignored){}
  pad=new PadBridge(new File(base,"android-pad.state"));
  // Shared-memory pad + motion page (iss_input_shm.h); the state file stays as the fallback.
  input=new InputChannel(new File(base,"input.shm"));
  if(input.open()){
   pad.setChannel(input);
   motion=new MotionSensors(this,input);
   motion.applySettings(getSharedPreferences("iss",0));
   record("Input: shared memory; motion sensors "+(motion.available()?"available":"missing"));
  }else{input=null;record("Input: state file (shared memory unavailable)");}
  audio=new AudioBridge(new File(base,"audio.fifo"));
  frame=new FrameLayout(this);frame.setBackgroundColor(0xff000000);
  surface=new SurfaceView(this);frame.addView(surface);
  updateDisplayRate();
  controller=new TouchControllerOverlay(this,pad,false);frame.addView(controller);
  status=new TextView(this);status.setText(AppLanguage.text("AOT ready. Waiting for the first frame…","AOT pronto. Aguardando o primeiro quadro…"));
  status.setGravity(Gravity.CENTER);status.setTextColor(0xffe0c891);status.setTextSize(18);

  frame.addView(status);
  menu=new BionicPlayerMenu(this,frame,controller,pad,this::restartGame);
  setContentView(frame);
  frame.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or_,ob)->updateVideoSize());
  frame.post(this::updateVideoSize);
  surface.getHolder().addCallback(this);
  record("Activity initialized");
 }
 private void applyFullscreen(){
  // Fullscreen selects image fill, not the visibility of Android's system bars.
  // Keep the whole landscape area available in fit (16:9), crop and stretch modes.
  getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
  getWindow().getDecorView().setSystemUiVisibility(5894);
  screenMode=BionicVideoSettings.gameDisplayMode(getSharedPreferences("iss",0));
  if(frame!=null)frame.post(this::updateVideoSize);
 }
 @Override public void onWindowFocusChanged(boolean focused){super.onWindowFocusChanged(focused);if(focused)applyFullscreen();}
 void updateDisplayRate(){
  float hz=BionicDisplayRate.apply(this);
  IssPresent.frameRate(hz);
  record("Display: requested "+hz+" Hz; source limit="+BionicPerformanceSettings.limit(getSharedPreferences("iss",0)));
  if(surface!=null&&surface.getHolder().getSurface().isValid())try{surface.getHolder().getSurface().setFrameRate(hz,Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);}catch(Exception e){record("Display frame-rate hint: "+e.getMessage());}
 }
 private void updateVideoSize(){
  if(frame==null||surface==null)return;
  int w=frame.getWidth(),h=frame.getHeight();if(w<1||h<1)return;
  float scale="crop".equals(screenMode)?Math.max(w/1280f,h/720f):Math.min(w/1280f,h/720f);
  int vw="stretch".equals(screenMode)?w:Math.max(1,Math.round(1280*scale));
  int vh="stretch".equals(screenMode)?h:Math.max(1,Math.round(720*scale));
  FrameLayout.LayoutParams p=(FrameLayout.LayoutParams)surface.getLayoutParams();
  if(p.width!=vw||p.height!=vh||p.gravity!=Gravity.CENTER){
   p.width=vw;p.height=vh;p.gravity=Gravity.CENTER;surface.setLayoutParams(p);
  }
 }
 private Process process(String... command)throws IOException{
  ProcessBuilder p=new ProcessBuilder(command).redirectErrorStream(true);
  Map<String,String> e=p.environment();e.put("FXD_FILES",files);
  e.put("ISS_GAME_DIR",getIntent().getStringExtra("game_dir"));
  e.put("ISS_APP_LANGUAGE",AppLanguage.gameLanguage());
  e.put("ISS_BIONIC","1");e.put("ISS_ANDROID_INPUT","1");
  e.put("ISS_BIONIC_DRIVER",BionicDriverSettings.selection(this));
  e.put("ISS_CUSTOM_DRIVER",BionicDriverSettings.customLibrary(this).getPath());
  String outputResolution=BionicVideoSettings.outputResolution(getSharedPreferences("iss",0));
  String[] dimensions=outputResolution.split("x");
  e.put("ISS_SCREEN_W",dimensions[0]);e.put("ISS_SCREEN_H",dimensions[1]);
  e.put("ISS_PRESENT_SOCKET",base+"/present.sock");
  e.put("TLG_PAD_FILE",base+"/android-pad.state");
  if(input!=null)e.put("ISS_INPUT_SHM",input.path());
  e.put("ISS_FEX_CACHE_DIR",base+"/fex-cache/");
  e.put("TLG_SHOW_FPS","0");
  e.put("TLG_ANDROID_FPS_ONLY","1");
  android.content.SharedPreferences prefs=getSharedPreferences("iss",0);
  e.put("ISS_PERFORMANCE_STATE_FILE",base+"/performance.state");
  BionicRendererSettings.environment(prefs,e);
  boolean fsr3=prefs.getBoolean("fsr3",false);
  e.put("TLG_UPSCALER",fsr3?"fsr3":"none");
  if(fsr3){
   // The upscaler exclusively owns render resolution while active:
   //   Performance 640x360 -> 1280x720; Quality 960x540 -> 1280x720.
   // The corresponding executable patch is still required internally, but
   // manual resolution-patch preferences must not be combined with it.
   e.put("TLG_UPSCALE_PRESET",Integer.toString(BionicVideoSettings.fsrEnginePreset(prefs)));
   e.put("TLG_FSR_SHARPNESS",BionicVideoSettings.fsrSharpnessValue(prefs));
   e.put("TLG_FSR_SHARPEN",BionicVideoSettings.fsrSharpenEnabled(prefs)?"1":"0");
   e.put("TLG_REACTIVE","0");
   e.put("TLG_JITTER","1");
   e.put("TLG_RENDER_RES",BionicVideoSettings.fsrInputSize(prefs));

  }
  e.put("ISS_PATCHES",BionicAotPreparation.patches(prefs));
  String aotToken=getIntent().getStringExtra("aot_token");
  if(aotToken!=null){e.put("ISS_AOT_MODE","run");e.put("ISS_AOT_TOKEN",aotToken);}
  e.put("TLG_BP09","0");e.put("TLG_BC_TINY","0");
  e.put("TLG_OUTPUT_RES",outputResolution);
  return p.start();
 }
 @Override public void surfaceCreated(SurfaceHolder h){
  if(destroyed||started)return;
  started=true;
  try{
   String result=IssPresent.start(h,base+"/present.sock","stretch".equals(screenMode));
   record(result);
   updateDisplayRate();
   if(!result.startsWith("bridge running:")){error(result);return;}
   audio.start();if(!audio.awaitReady(5000)){error(AppLanguage.text("Audio FIFO did not start","O áudio FIFO não iniciou"));return;}
   worker.execute(()->{
    try(BionicSession.Guard ignored=BionicSession.acquire(getFilesDir())){
     BionicSaveArchive.recover(new File(base,"user/savedata"));
     synchronized(this){
      if(destroyed||restarting)return;
      record("Executing native Bionic inFAMOUS");
      game=process("/system/bin/sh",base+"/run-bionic.sh");
     }
     try{
     try(BufferedReader in=new BufferedReader(new InputStreamReader(game.getInputStream(),StandardCharsets.UTF_8));
         BufferedWriter out=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(new File(files,"iss.log"),true),StandardCharsets.UTF_8));
         Writer shared=sharedLog()){
      String line; boolean booting=true;
      while((line=in.readLine())!=null){
       out.write(line);out.newLine();shared.write(line);shared.write('\n');
       if(!booting && !in.ready()){out.flush();shared.flush();}
       if(booting){
        out.flush();shared.flush();
        if(line.startsWith("GPU: window"))bootMessage("Vulkan pronto. Carregando o jogo…");
        else if(line.startsWith("Starting linked module"))bootMessage("Inicializando os módulos do jogo…");
        else if(line.startsWith("AOT: image checked"))bootMessage("Código ARM64 carregado. Aguardando vídeo…");
        if(lastFrames>=0)booting=false;
       }
      }
     }
     int exit=game.waitFor();record("Bionic game exited "+exit);
     try(Writer shared=new OutputStreamWriter(new FileOutputStream(sharedLogFile(),true),StandardCharsets.UTF_8)){shared.write("Game exited "+exit+"\n");
      // Native AOT misses (the code address that had no native unit) live in the app's private files.
      File misses=new File(getFilesDir(),"issport/out/aot-misses.log");
      if(misses.isFile()&&misses.length()>0){
       shared.write("---- aot-misses.log ----\n");
       byte[] data=java.nio.file.Files.readAllBytes(misses.toPath());
       shared.write(new String(data,0,Math.min(data.length,65536),StandardCharsets.UTF_8));
      }
     }catch(Exception logFailed){}
     if(!destroyed&&!restarting)error(AppLanguage.text("Game stopped (","O jogo parou (")+exit+AppLanguage.text("). Export log.","). Exporte o log."));
     }finally{
      // Hold the save lock until the native writer has actually exited, even on Activity teardown.
      if(game.isAlive())game.destroyForcibly();
      boolean interrupted=false;
      for(;;)try{game.waitFor();break;}catch(InterruptedException e){interrupted=true;}
      if(interrupted)Thread.currentThread().interrupt();
     }
    }catch(Exception ex){if(!destroyed)error(ex.toString());}
   });
   poll();
  }catch(Exception ex){error(ex.toString());}
 }
 private void showGraffitiGuideIfRequested(){
  if(destroyed || failed || graffitiGuideDialog!=null)return;
  // The native GPU records a guide request without touching an unavailable
  // ImGui context. Show the full instructions using the Android Activity.
  final File marker=new File(base,"android-pad.state.guide");
  if(!marker.isFile())return;
  graffitiGuideDialog=new android.app.AlertDialog.Builder(this)
   .setTitle(AppLanguage.text("Graffiti without a gyroscope", "Grafite sem giroscópio"))
   .setMessage(AppLanguage.text("L3 + R3: toggle sensor mode and hold the can sideways.\n\n", "L3 + R3: ativar ou desativar o modo sensor e segurar a lata de lado.\n\n")
      +AppLanguage.text("✕ (X): shake the can.\n\n", "✕ (X): sacudir a lata.\n\n")
      +AppLanguage.text("R2: spray. Aim with the left stick; small movements improve precision.\n\n", "R2: pintar. Mire com o analógico esquerdo; movimentos pequenos dão mais precisão.\n\n")
      +AppLanguage.text("L3 + R3 again: return to walking.", "L3 + R3 novamente: voltar a andar."))
   .setPositiveButton(AppLanguage.text("Done","Entendi"),(dialog,which)->{})
   .create();
  graffitiGuideDialog.setOnDismissListener(dialog->{
   if(marker.exists()&&!marker.delete())record("Could not delete graffiti guide marker");
   graffitiGuideDialog=null;
  });
  graffitiGuideDialog.show();
  record("Native Android graffiti guide displayed (no ImGui Vulkan dependency)");
 }
 private void poll(){
  if(destroyed)return;
  float refresh=getWindowManager().getDefaultDisplay().getRefreshRate();
  if(refresh!=lastObservedRefresh){lastObservedRefresh=refresh;record("Display: Android reports "+refresh+" Hz");}
  showGraffitiGuideIfRequested();
  long n=IssPresent.frames();
  if(!failed&&n>0)status.setVisibility(View.GONE);
  if(n>0&&lastFrames<0){record("Bionic direct AHardwareBuffer frames active");lastFrames=n;}
  main.postDelayed(this::poll,1000);
 }
 private void bootMessage(String message){
  main.post(()->{if(!destroyed&&!failed&&lastFrames<0)status.setText(message);});
 }
 private void error(String message){failed=true;record("ERROR: "+message);main.post(()->{status.setText(message);status.setVisibility(View.VISIBLE);});}
 @Override public void surfaceChanged(SurfaceHolder h,int format,int w,int ht){}
 @Override public void surfaceDestroyed(SurfaceHolder h){}
 private void restartGame(){
  if(restarting||destroyed)return;restarting=true;status.setText(AppLanguage.text("Restarting inFAMOUS…", "Reiniciando inFAMOUS…"));status.setVisibility(View.VISIBLE);
  synchronized(this){if(game!=null)game.destroyForcibly();}
  worker.execute(()->main.post(()->{if(!destroyed){setResult(RESULT_FIRST_USER);finish();}}));
 }
 @Override protected void onActivityResult(int request,int result,android.content.Intent data){super.onActivityResult(request,result,data);if(BionicDriverSettings.result(this,request,result,data))return;if(request==FramegenSettings.IMPORT_DLL&&result==RESULT_OK&&data!=null&&data.getData()!=null)FramegenSettings.importDll(this,data.getData(),null);}
 @Override public void onBackPressed(){if(menu!=null)menu.toggle();}
 @Override public boolean dispatchKeyEvent(KeyEvent e){
  int code=e.getKeyCode();
  if(code==KeyEvent.KEYCODE_BACK||code==KeyEvent.KEYCODE_BUTTON_MODE){if(e.getAction()==KeyEvent.ACTION_UP&&menu!=null)menu.toggle();return true;}
  if(menu!=null&&menu.opened()){
   if(code==KeyEvent.KEYCODE_BUTTON_B){if(e.getAction()==KeyEvent.ACTION_UP)menu.close();return true;}
   return super.dispatchKeyEvent(e);
  }
  return pad!=null&&pad.key(e)||super.dispatchKeyEvent(e);
 }
 @Override public boolean dispatchTouchEvent(MotionEvent e){
  float density=getResources().getDisplayMetrics().density;int action=e.getActionMasked();
  if(action==MotionEvent.ACTION_DOWN){edgeX=e.getX();edgeY=e.getY();edgeGesture=menu!=null&&!menu.opened()&&edgeX<24*density;swipeConsumed=false;}
  if(swipeConsumed){if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)swipeConsumed=false;return true;}
  if(action==MotionEvent.ACTION_MOVE&&menu!=null){float dx=e.getX()-edgeX,dy=e.getY()-edgeY;
   if((edgeGesture&&dx>55*density&&Math.abs(dy)<80*density)||(menu.opened()&&dx< -70*density&&Math.abs(dy)<80*density)){
    MotionEvent cancel=MotionEvent.obtain(e);cancel.setAction(MotionEvent.ACTION_CANCEL);super.dispatchTouchEvent(cancel);cancel.recycle();menu.toggle();edgeGesture=false;swipeConsumed=true;return true;
   }
  }
  return super.dispatchTouchEvent(e);
 }
 @Override public boolean onGenericMotionEvent(MotionEvent e){return menu!=null&&menu.opened()?super.onGenericMotionEvent(e):pad!=null&&pad.motion(e)||super.onGenericMotionEvent(e);}
 @Override protected void onPause(){
  super.onPause();if(menu!=null)menu.pause();
  if(pad!=null)pad.reset();if(audio!=null)audio.pause();
  if(motion!=null)motion.stop();
 }
 /** Motion settings changed in a menu: pushed to the game at once, sensors started/stopped. */
 void motionSettingsChanged(){
  if(motion==null)return;
  motion.applySettings(getSharedPreferences("iss",0));
  motion.stop();motion.start();
 }
 @Override public void onConfigurationChanged(android.content.res.Configuration c){
  super.onConfigurationChanged(c);if(motion!=null)motion.displayRotated();
 }
 @Override protected void onResume(){
  super.onResume();applyFullscreen();
  if(audio!=null)audio.resume();if(menu!=null)menu.resume();
  if(motion!=null)motion.start();
 }
 @Override protected void onDestroy(){
  synchronized(this){destroyed=true;if(game!=null)game.destroyForcibly();}
  main.removeCallbacksAndMessages(null);
  if(graffitiGuideDialog!=null){
   graffitiGuideDialog.setOnDismissListener(null);
   graffitiGuideDialog.dismiss();
   graffitiGuideDialog=null;
  }
  if(menu!=null)menu.destroy();
  IssPresent.stop();if(audio!=null)audio.stop();
  worker.shutdown();super.onDestroy();
 }
}
