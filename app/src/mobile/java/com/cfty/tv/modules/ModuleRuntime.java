package com.cfty.tv.modules;
import android.app.Activity;import android.app.AlertDialog;import android.content.*;import android.graphics.BitmapFactory;import android.net.Uri;import android.os.Bundle;import android.view.View;import android.widget.*;
import com.fongmi.vodplus.module.*;
import java.io.*;import java.net.HttpURLConnection;import java.net.URL;import java.util.*;import java.util.concurrent.*;import java.util.function.*;
/** 第九十七刀：模块运行时，Loader 加载入口、Environment 与 PageHost 最小实现。未接能力明确抛错，supports 只声明 lifecycle。 */
final class ModuleRuntime {
    private static final Map<String,ModuleEntry> CACHE=new ConcurrentHashMap<>();
    static ModuleEntry load(Context ctx,ModuleRegistry reg,ModuleRegistry.Item item)throws Exception{
        ModuleEntry e=CACHE.get(item.id+":"+item.digest);if(e!=null)return e;
        File archive=reg.archive(item);ModulePackage pack=new ModulePackage(archive);
        if(!pack.signer.equals(item.signer)||!pack.digest.equals(item.digest))throw new SecurityException("模块包与注册表不一致");
        File root=reg.root(item);
        // 第九十八刀：不只看 classes.dex，任一文件缺失（半成品）就重新解包覆盖修复。
        boolean complete=true;for(String path:pack.manifest.files.keySet())if(!new File(root,path).isFile()){complete=false;break;}
        if(!complete)pack.extract(root);
        // DexClassLoader 加载前 archive 必须只读（较高 targetSdk 规则），兜底再标一次。
        archive.setReadOnly();
        ModuleClassLoader loader=new ModuleClassLoader(archive.getPath(),ctx.getCodeCacheDir().getPath(),new File(root,"lib/"+android.os.Build.SUPPORTED_ABIS[0]).getPath(),ModuleEntry.class.getClassLoader());
        e=(ModuleEntry)loader.loadClass(item.entry).getDeclaredConstructor().newInstance();
        e.attach(new Env(ctx.getApplicationContext(),reg,item,root,archive));
        CACHE.put(item.id+":"+item.digest,e);return e;
    }
    static void evict(String id){CACHE.keySet().removeIf(k->k.startsWith(id+":"));}
    static final class Env implements ModuleEnvironment,HostServices{
        private final Context ctx;private final ModuleRegistry reg;private final ModuleRegistry.Item item;private final File root,archive;
        Env(Context c,ModuleRegistry r,ModuleRegistry.Item i,File root,File a){ctx=c;reg=r;item=i;this.root=root;archive=a;}
        public String moduleId(){return item.id;}public String abi(){return android.os.Build.SUPPORTED_ABIS[0];}
        public Context context(){return ctx;}public File assetsDirectory(){return new File(root,"assets");}
        public File nativeDirectory(){return new File(root,"lib/"+abi());}public File dataDirectory(){return reg.data(item.id);}
        public File archive(){return archive;}public HostServices host(){return this;}
        public boolean supports(String f){return "lifecycle".equals(f);}
        public void log(String id,String msg){android.util.Log.i("TyModule",id+" "+msg);}
        public String request(String method,String url,Map<String,String> headers,String body)throws Exception{
            HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();c.setRequestMethod(method==null?"GET":method);
            if(headers!=null)for(Map.Entry<String,String> e:headers.entrySet())c.setRequestProperty(e.getKey(),e.getValue());
            if(body!=null){c.setDoOutput(true);try(OutputStream o=c.getOutputStream()){o.write(body.getBytes("UTF-8"));}}
            try(InputStream in=c.getInputStream();ByteArrayOutputStream o=new ByteArrayOutputStream()){byte[]b=new byte[8192];for(int n;(n=in.read(b))>=0;)o.write(b,0,n);return o.toString("UTF-8");}
        }
        public void registerSource(ModuleSource s){throw new UnsupportedOperationException("引擎接入在下一刀");}
        public void removeSource(String id,String instance){throw new UnsupportedOperationException("引擎接入在下一刀");}
    }
    static final class Host implements PageHost{
        final TyModulePageActivity act;private final Env env;private final String instance;
        Host(TyModulePageActivity a,Env e,String i){act=a;env=e;instance=i==null?"":i;}
        public Context context(){return act;}public ModuleEnvironment environment(){return env;}public String instanceId(){return instance;}
        public void openPage(String route,String inst){act.openRoute(route,inst);}
        public void openSheet(String route,String inst){act.openRoute(route,inst);}
        public void back(){act.finish();}
        public void openDetail(String k,String id,String t,String p){throw new UnsupportedOperationException("详情接入在下一刀");}
        public void play(String url,String title){throw new UnsupportedOperationException("播放接入在下一刀");}
        public void message(String t){Toast.makeText(act,t,Toast.LENGTH_SHORT).show();}
        public void image(String url,ImageView v){new Thread(()->{try{try(InputStream in=new URL(url).openStream()){android.graphics.Bitmap b=BitmapFactory.decodeStream(in);act.runOnUiThread(()->v.setImageBitmap(b));}}catch(Exception ignored){}}).start();}
        public void style(View v){}
        public PageWidgets widgets(){throw new UnsupportedOperationException("宿主控件在下一刀");}
        public VpnControl vpn(){throw new UnsupportedOperationException("VPN 不接");}
        public void launch(Intent intent,Consumer<ExternalResult> r){act.launchFor(intent,r);}
        public void permissions(String[] p,Consumer<Map<String,Boolean>> r){act.askPermissions(p,r);}
        public void dialog(String title,View content,String action,Runnable confirm){
            AlertDialog.Builder b=new AlertDialog.Builder(act).setTitle(title).setView(content).setNegativeButton("取消",null);
            if(confirm!=null)b.setPositiveButton(action==null?"确定":action,(d,w)->confirm.run());
            b.show();
        }
        public void choose(String title,String[] items,IntConsumer r){new AlertDialog.Builder(act).setTitle(title).setItems(items,(d,w)->r.accept(w)).show();}
        public <T> void request(Callable<T> a,Consumer<T> ok,Consumer<Throwable> fail){
            new Thread(()->{try{T v=a.call();act.runOnUiThread(()->ok.accept(v));}catch(Throwable e){act.runOnUiThread(()->fail.accept(e));}}).start();
        }
    }
}
