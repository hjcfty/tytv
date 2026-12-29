package com.cfty.tv.modules;
import android.app.Activity;import android.content.*;import android.os.Bundle;import com.fongmi.vodplus.module.*;
import java.util.*;import java.util.function.Consumer;
/** 第九十七刀：模块页面容器，路由栈在 Activity 内逐级返回。 */
public final class TyModulePageActivity extends Activity {
    private ModuleRegistry reg;private ModuleRegistry.Item item;private ModuleEntry entry;
    private ModulePage page;private boolean shown;private Consumer<ExternalResult> pending;
    private Consumer<Map<String,Boolean>> pendingPerm;
    @Override protected void onCreate(Bundle s){super.onCreate(s);reg=new ModuleRegistry(this);
        item=reg.find(getIntent().getStringExtra("id"));
        if(item==null||!item.enabled){ModuleErrors.show(this,"模块打开失败",
            item==null?"找不到这个模块，可能已卸载。":"模块「"+item.name+"」已停用，先在模块插件页启用。",this::finish);return;}
        String route=getIntent().getStringExtra("route");
        new Thread(()->{try{entry=ModuleRuntime.load(this,reg,item);
            runOnUiThread(()->show(route==null?"":route,"",s));}
            catch(Exception|LinkageError e){runOnUiThread(()->fail(e));}}).start();
    }
    void openRoute(String route,String inst){show(route,inst,null);}
    private void show(String route,String inst,Bundle state){
        try{PageProvider p=entry.pages();if(p==null){fail(new IllegalStateException("模块没有页面"));return;}
            if(page!=null)page.destroy();
            page=p.create(route,inst==null?"":inst);
            ModuleRuntime.Env env=new ModuleRuntime.Env(getApplicationContext(),reg,item,reg.root(item),reg.archive(item));
            setContentView(page.createView(new ModuleRuntime.Host(this,env,inst),state));
            shown=false;showPage();
        }catch(RuntimeException|LinkageError e){fail(e);}
    }
    private void showPage(){if(page!=null&&!shown){shown=true;page.onVisible();}}
    @Override protected void onResume(){super.onResume();showPage();}
    @Override protected void onPause(){if(shown){shown=false;page.onHidden();}super.onPause();}
    @Override protected void onSaveInstanceState(Bundle s){if(page!=null)page.saveState(s);super.onSaveInstanceState(s);}
    @Override protected void onDestroy(){if(page!=null)page.destroy();super.onDestroy();}
    @Override public void onBackPressed(){if(page==null||!page.onBack())super.onBackPressed();}
    void launchFor(Intent intent,Consumer<ExternalResult> r){pending=r;startActivityForResult(intent,9702);}
    void askPermissions(String[] p,Consumer<Map<String,Boolean>> r){pendingPerm=r;requestPermissions(p,9703);}
    @Override protected void onActivityResult(int req,int res,Intent data){super.onActivityResult(req,res,data);
        if(req==9702&&pending!=null){Consumer<ExternalResult> r=pending;pending=null;r.accept(new ExternalResult(res,data));}}
    @Override public void onRequestPermissionsResult(int req,String[] p,int[] g){super.onRequestPermissionsResult(req,p,g);
        if(req==9703&&pendingPerm!=null){Map<String,Boolean> m=new HashMap<>();
            for(int i=0;i<p.length;i++)m.put(p[i],g.length>i&&g[i]==android.content.pm.PackageManager.PERMISSION_GRANTED);
            Consumer<Map<String,Boolean>> r=pendingPerm;pendingPerm=null;r.accept(m);}}
    private boolean failed;
    private void fail(Throwable e){if(failed)return;failed=true;
        ModuleErrors.show(this,"模块打开失败",
            ModuleErrors.describe("模块页面没有打开。返回后可以重试，或在模块插件页停用/卸载这个模块。",e),this::finish);}
}
