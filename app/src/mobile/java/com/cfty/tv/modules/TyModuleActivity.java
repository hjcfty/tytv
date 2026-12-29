package com.cfty.tv.modules;
import android.app.Activity;import android.app.AlertDialog;import android.content.*;import android.graphics.Color;import android.graphics.drawable.GradientDrawable;import android.net.Uri;import android.os.Bundle;import android.view.*;import android.widget.*;
import com.fongmi.vodplus.module.ModuleEntry;
import java.io.*;import java.net.*;import java.util.*;
/** 第九十七刀：模块插件页，红白/黑色跟随天扬应用主题。安装 .vpm 先验签再弹信任确认。 */
public final class TyModuleActivity extends Activity {
    private static final int RED=0xFFEC4141;
    private int BG,CARD,FG,FG2,CHIP,STROKE;private ModuleRegistry reg;private LinearLayout list;
    @Override protected void onCreate(Bundle s){super.onCreate(s);reg=new ModuleRegistry(this);ModuleHost103.ensure(this,reg);palette();build();if(handleOpenModule(getIntent()))return;handleInstallIntent(getIntent());}
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);if(handleOpenModule(intent))return;handleInstallIntent(intent);}
    /** 第一百零三刀：桌面快捷中转。页面 Activity 不对外导出，快捷方式先到这里，
     *  模块已卸载/停用提示不崩，正常则直达对应 route 后退出中转页。 */
    private boolean handleOpenModule(Intent intent){
        if(intent==null||!intent.hasExtra("open_module_id"))return false;
        String id=intent.getStringExtra("open_module_id");
        String route=intent.getStringExtra("open_module_route");
        intent.removeExtra("open_module_id");intent.removeExtra("open_module_route");
        ModuleRegistry.Item item=reg.find(id);
        if(item==null||!item.enabled){
            ModuleErrors.show(this,"模块打开失败",
                item==null?"这个模块已卸载，桌面快捷方式已失效，可以长按删除它。"
                    :"模块「"+item.name+"」已停用，先在模块插件页启用。",this::finish);
            return true;}
        Intent page=new Intent(this,TyModulePageActivity.class);
        page.putExtra("id",item.id);page.putExtra("route",route==null?"":route);page.putExtra("instance","");
        startActivity(page);finish();return true;
    }
    /** 第一百刀：接 vodplus://module?url=… 交接。只认 http/https 下载地址，
     *  下载到私有 cache 后走与手动导入同一条验签→信任确认→安装链，不绕过。 */
    private void handleInstallIntent(Intent intent){
        if(intent==null||intent.getData()==null)return;
        Uri data=intent.getData();
        if(!"vodplus".equals(data.getScheme())||!"module".equals(data.getHost()))return;
        String url=data.getQueryParameter("url");
        if(url==null||!(url.startsWith("https://")||url.startsWith("http://"))){
            ModuleErrors.show(this,"安装链接无效","模块安装链接缺少有效的下载地址，未安装。",(Runnable)null);return;}
        toast("正在下载模块…");
        new Thread(()->{
            File tmp=new File(getCacheDir(),"install-"+System.currentTimeMillis()+".vpm");
            try{
                HttpURLConnection conn=(HttpURLConnection)new URL(url).openConnection();
                conn.setConnectTimeout(15000);conn.setReadTimeout(60000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent","okhttp/5.4.0");
                int code=conn.getResponseCode();
                if(code<200||code>=300)throw new IOException("下载失败，服务器返回 "+code);
                long total=0;
                try(InputStream in=conn.getInputStream();FileOutputStream out=new FileOutputStream(tmp)){
                    byte[]b=new byte[8192];int n;
                    while((n=in.read(b))>=0){total+=n;
                        if(total>200L*1024*1024)throw new IOException("模块包超过 200MB，已停止下载");
                        out.write(b,0,n);}}
                ModulePackage pack=new ModulePackage(tmp);pack.manifest.requireCurrentSdk();
                runOnUiThread(()->trust(tmp,pack));
            }catch(Exception ex){tmp.delete();runOnUiThread(()->ModuleErrors.show(this,"下载或验签失败",
                "模块没有下载成功或没有通过校验，未安装。可以检查网络后在仓库里重新点安装。",ex));}
        }).start();
    }
    @Override protected void onResume(){super.onResume();if(list!=null)render();}
    private void palette(){boolean light=getSharedPreferences("ty_app_theme",0).getBoolean("light",true);
        if(light){BG=0xFFF7F7F9;CARD=Color.WHITE;FG=0xFF222222;FG2=0xFF777777;CHIP=0xFFF0F0F2;STROKE=0xFFE3E3E8;}
        else{BG=0xFF23232E;CARD=0xFF33333F;FG=Color.WHITE;FG2=0xFFAAAAAA;CHIP=0xFF3D3D4A;STROKE=0xFF444452;}}
    private int dp(int v){return (int)(v*getResources().getDisplayMetrics().density+0.5f);}
    private TextView text(String t,int sp,int color,boolean bold){TextView v=new TextView(this);v.setText(t);v.setTextSize(sp);v.setTextColor(color);if(bold)v.setTypeface(null,android.graphics.Typeface.BOLD);return v;}
    private GradientDrawable bg(int color,int r){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(r));d.setStroke(dp(1),STROKE);return d;}
    private void build(){
        ScrollView scroll=new ScrollView(this);scroll.setBackgroundColor(BG);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(18),dp(36),dp(18),dp(28));scroll.addView(root);
        TextView title=text("模块插件",26,FG,true);title.setGravity(Gravity.CENTER);root.addView(title);
        TextView sub=text("导入 .vpm 模块，验签通过后确认发布者指纹再安装。模块与应用同权限，只装可信来源。长按模块可查看详情。",13,FG2,false);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);lp.bottomMargin=dp(16);root.addView(sub,lp);
        Button install=new Button(this);install.setText("导入模块 .vpm");install.setTextColor(Color.WHITE);install.setBackground(bg(RED,12));
        install.setOnClickListener(v->{Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);startActivityForResult(i,9701);});
        root.addView(install,new LinearLayout.LayoutParams(-1,dp(52)));
        list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams llp=new LinearLayout.LayoutParams(-1,-2);llp.topMargin=dp(16);root.addView(list,llp);
        setContentView(scroll);render();
    }
    private void render(){
        list.removeAllViews();
        if(reg.items().isEmpty()){list.addView(text("还没有安装模块",15,FG2,false));return;}
        for(ModuleRegistry.Item item:new ArrayList<>(reg.items())){
            LinearLayout card=new LinearLayout(this);card.setOrientation(LinearLayout.VERTICAL);card.setBackground(bg(CARD,14));card.setPadding(dp(16),dp(14),dp(16),dp(14));
            // 第一百零一刀：列表只留看得懂的，id/类型/指纹收进长按详情。
            card.addView(text(item.name,17,FG,true));
            String mark=item.skinExclusive?" · 皮肤":"";
            if(item.id.equals(ModuleHost103.defaultHomeId(this)))mark+=" · 默认首页";
            card.addView(text("版本 "+item.version+" · "+(item.enabled?"已启用":"已停用")+mark,13,FG2,false));
            card.setOnLongClickListener(v->{showDetail(item);return true;});
            LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
            Button open=btn("打开",RED,Color.WHITE);open.setEnabled(item.enabled);
            open.setOnClickListener(v->{Intent i=new Intent(this,TyModulePageActivity.class);i.putExtra("id",item.id);i.putExtra("route",item.desktopRoute==null?"":item.desktopRoute);startActivity(i);});
            Button toggle=btn(item.enabled?"停用":"启用",CHIP,FG);
            toggle.setOnClickListener(v->toggle(item));
            Button del=btn("卸载",CHIP,RED);del.setOnClickListener(v->confirmDelete(item));
            row.addView(open,new LinearLayout.LayoutParams(0,dp(44),1));row.addView(toggle,new LinearLayout.LayoutParams(0,dp(44),1));row.addView(del,new LinearLayout.LayoutParams(0,dp(44),1));
            LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(-1,-2);rlp.topMargin=dp(10);card.addView(row,rlp);
            LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(-1,-2);clp.bottomMargin=dp(12);list.addView(card,clp);
        }
    }
    private Button btn(String t,int color,int fg){Button b=new Button(this);b.setText(t);b.setTextColor(fg);b.setBackground(bg(color,10));return b;}
    /** 第一百零三刀：长按详情加操作——皮肤设/取消默认首页、添加到桌面、
     *  底栏标签开关（文案写清长按底栏「应用」打开，底栏五格已满不加第 6 格）。 */
    private void showDetail(ModuleRegistry.Item item){
        ModuleHost103.ensure(this,reg);
        String msg="版本 "+item.version+" · "+(item.enabled?"已启用":"已停用")
            +(item.skinExclusive?"\n完整皮肤（首页路由 "+item.homeRoute+"）":"")
            +"\n\n模块 ID\n"+item.id
            +"\n\n类型\n"+item.kind
            +"\n\n发布者指纹\n"+item.signer;
        ScrollView scroll=new ScrollView(this);
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20),dp(8),dp(20),dp(8));scroll.addView(box);
        box.addView(text(msg,14,FG,false));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(item.name).setView(scroll)
            .setPositiveButton("关闭",null).create();
        if(item.skinExclusive){
            boolean isDefault=item.id.equals(ModuleHost103.defaultHomeId(this));
            Button home=btn(isDefault?"取消默认首页（恢复官方首页）":"设为默认首页",CHIP,FG);
            home.setEnabled(item.enabled||isDefault);
            home.setOnClickListener(v->{ModuleHost103.setDefaultHomeId(this,isDefault?"":item.id);
                toast(isDefault?"已恢复官方首页":"已设为默认首页，冷启动进入皮肤页；桌面长按图标「原始首页」可临时恢复");
                dialog.dismiss();render();});
            LinearLayout.LayoutParams hlp=new LinearLayout.LayoutParams(-1,dp(48));hlp.topMargin=dp(14);
            box.addView(home,hlp);
            if(!item.enabled&&!isDefault)box.addView(text("皮肤已停用，先启用再设为默认首页。",12,FG2,false));
        }
        Button desktop=btn("添加到桌面",CHIP,FG);
        desktop.setOnClickListener(v->{dialog.dismiss();
            // tabs 声明未持久化时先后台加载补抓，再取 desktopRoute/tabs 首个 route。
            new Thread(()->{if(ModuleHost103.tabsOf(item).isEmpty()&&item.enabled){
                    try{ModuleRuntime.load(this,reg,item);}catch(Exception|LinkageError ignored){}}
                runOnUiThread(()->ModuleHost103.requestDesktopShortcut(this,reg,item));}).start();});
        LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(-1,dp(48));dlp.topMargin=dp(10);
        box.addView(desktop,dlp);
        Button tabs=btn("底栏标签："+(item.tabsEnabled?"已开启":"已关闭")
            +"（长按底栏「应用」打开）",CHIP,FG);
        tabs.setOnClickListener(v->{dialog.dismiss();toggleTabs(item);});
        LinearLayout.LayoutParams tlp=new LinearLayout.LayoutParams(-1,dp(48));tlp.topMargin=dp(10);
        box.addView(tabs,tlp);
        box.addView(text("底栏五格已满，模块标签不占底栏格子；开启后长按底栏「应用」弹出标签列表。",12,FG2,false));
        dialog.show();
    }
    private void toggleTabs(ModuleRegistry.Item item){
        if(item.tabsEnabled){item.tabsEnabled=false;reg.save();toast("已关闭底栏标签");return;}
        if(!item.enabled){toast("模块已停用，先启用再开底栏标签");return;}
        new Thread(()->{try{ModuleRuntime.load(this,reg,item);
                if(ModuleHost103.tabsOf(item).isEmpty()){
                    runOnUiThread(()->toast("这个模块没有声明底栏标签，开关保持关闭"));return;}
                item.tabsEnabled=true;reg.save();
                runOnUiThread(()->toast("已开启底栏标签，长按底栏「应用」打开"));}
            catch(Exception|LinkageError ex){runOnUiThread(()->ModuleErrors.show(this,"开启失败",
                "模块「"+item.name+"」加载失败，底栏标签未开启。",ex));}}).start();
    }
    private void toggle(ModuleRegistry.Item item){
        ModuleHost103.ensure(this,reg);
        // 第一百零三刀皮肤互斥：启用第二套皮肤先确认切换并停用旧皮肤。
        if(!item.enabled&&item.skinExclusive){
            ModuleRegistry.Item other=ModuleHost103.enabledSkinOther(reg,item.id);
            if(other!=null){
                new AlertDialog.Builder(this).setTitle("切换皮肤")
                    .setMessage("完整皮肤同时只能启用一套。启用「"+item.name
                        +"」将停用当前皮肤「"+other.name+"」"
                        +(other.id.equals(ModuleHost103.defaultHomeId(this))
                            ?"，默认首页随之转移到新皮肤。":"，默认首页保持不变。"))
                    .setNegativeButton("取消",null)
                    .setPositiveButton("切换并启用",(d,w)->doToggle(item,other))
                    .show();
                return;
            }
        }
        doToggle(item,null);
    }
    private void doToggle(ModuleRegistry.Item item,ModuleRegistry.Item disableOther){
        new Thread(()->{try{
            if(disableOther!=null){
                try{ModuleRuntime.load(this,reg,disableOther).onDisable();}
                catch(Exception|LinkageError ignored){}
                disableOther.enabled=false;
                ModuleVpnService.stopIfOwner(this,disableOther.id);
                ModuleProxy.clearIfOwner(disableOther.id);
                ModuleRuntime.clearReady(disableOther.id);ModuleEngines.evictModule(disableOther.id);
                if(disableOther.id.equals(ModuleHost103.defaultHomeId(this)))
                    ModuleHost103.setDefaultHomeId(this,item.id);
            }
            ModuleEntry e=ModuleRuntime.load(this,reg,item);
            if(item.enabled){try{e.stopProxy();}catch(Throwable ignored){}
                e.onDisable();item.enabled=false;reg.save();
                ModuleVpnService.stopIfOwner(this,item.id);
                ModuleProxy.clearIfOwner(item.id);
                ModuleRuntime.clearReady(item.id);ModuleEngines.evictModule(item.id);
                ModuleSources.syncSites(this);}
            else{e.onEnable();item.enabled=true;reg.save();ModuleSources.syncSites(this);
                try{e.onProxyEnabled();}catch(Throwable ignored){}
                if(ModuleRuntime.markReady(item))e.onHostReady();}
            ModuleHost103.refreshShortcuts(this);
            runOnUiThread(this::render);}
            catch(Exception|LinkageError ex){runOnUiThread(()->ModuleErrors.show(this,"启停失败",
                "模块「"+item.name+"」"+(item.enabled?"停用":"启用")+"失败，状态未改变。",ex));}}).start();
    }
    private void confirmDelete(ModuleRegistry.Item item){
        new AlertDialog.Builder(this).setTitle("卸载模块").setMessage("卸载「"+item.name+"」并删除它的数据？")
            .setNegativeButton("取消",null).setPositiveButton("卸载",(d,w)->{
                new Thread(()->{Throwable error=null;
                    try{ModuleEntry e=ModuleRuntime.load(this,reg,item);
                        if(item.enabled)e.onDisable();e.onUninstall();e.close();}
                    catch(Exception|LinkageError ex){error=ex;}
                    ModuleVpnService.stopIfOwner(this,item.id);
                    ModuleProxy.clearIfOwner(item.id);
                    if(item.id.equals(ModuleHost103.defaultHomeId(this)))
                        ModuleHost103.setDefaultHomeId(this,"");
                    ModuleRuntime.evict(item.id);ModuleSources.removeModule(this,item.id);
                    ModuleHost103.refreshShortcuts(this);
                    reg.remove(item);ModuleSources.syncSites(this);Throwable shown=error;
                    runOnUiThread(()->{render();if(shown!=null)ModuleErrors.show(this,"卸载回调失败",
                        "模块「"+item.name+"」已卸载并删除数据，但它的卸载回调执行失败。",shown);});}).start();
            }).show();
    }
    @Override protected void onActivityResult(int req,int res,Intent data){
        super.onActivityResult(req,res,data);
        if(req!=9701||res!=RESULT_OK||data==null||data.getData()==null)return;
        Uri uri=data.getData();
        new Thread(()->{
            File tmp=new File(getCacheDir(),"install-"+System.currentTimeMillis()+".vpm");
            try{
                try(InputStream in=getContentResolver().openInputStream(uri);FileOutputStream out=new FileOutputStream(tmp)){
                    byte[]b=new byte[8192];for(int n;(n=in.read(b))>=0;)out.write(b,0,n);}
                ModulePackage pack=new ModulePackage(tmp);pack.manifest.requireCurrentSdk();
                runOnUiThread(()->trust(tmp,pack));
            }catch(Exception ex){tmp.delete();runOnUiThread(()->ModuleErrors.show(this,"验签失败",
                "模块包没有通过校验，未安装。文件可能已损坏，或不是有效的 .vpm 模块包。",ex));}
        }).start();
    }
    private void trust(File tmp,ModulePackage pack){
        ModuleManifest m=pack.manifest;ModuleRegistry.Item old=reg.find(m.id);
        String msg=m.name+" "+m.version+"\n"+m.id+" · "+m.kind+"\n发布者指纹\n"+pack.signer+"\n\n模块与应用同权限运行，只装可信来源。";
        if(old!=null&&!old.signer.equals(pack.signer)&&!pack.signer.equals(pack.previousSigner))msg+="\n\n警告：与已安装版发布者不同！";
        if(old!=null&&m.versionCode<old.versionCode){tmp.delete();
            ModuleErrors.show(this,"拒绝降级安装","已安装版本 "+old.version+"（"+old.versionCode+"），"
                +"导入版本 "+m.version+"（"+m.versionCode+"）更低，未安装。",(Runnable)null);return;}
        new AlertDialog.Builder(this).setTitle("确认安装模块").setMessage(msg)
            .setNegativeButton("取消",(d,w)->tmp.delete())
            .setPositiveButton("信任并安装",(d,w)->install(tmp,pack)).show();
    }
    private void install(File tmp,ModulePackage pack){
        new Thread(()->{
            ModuleManifest m=pack.manifest;ModuleRegistry.Item old=reg.find(m.id);
            boolean sameDigest=old!=null&&pack.digest.equals(old.digest);
            ModuleRegistry.Item item=new ModuleRegistry.Item();
            item.id=m.id;item.name=m.name;item.version=m.version;item.versionCode=m.versionCode;item.kind=m.kind;
            item.entry=m.entry;item.desktopRoute=m.desktopRoute;item.signer=pack.signer;item.digest=pack.digest;
            item.enabled=old==null||old.enabled;item.lifecycle=m.lifecycle;
            item.declarations=declarationsOf(m);
            // 第一百零三刀：皮肤/图标/sdk 落盘；旧版的用户开关（底栏标签）保留。
            item.homeRoute=m.homeRoute;item.skinExclusive=m.skin.exclusive();
            item.icon=m.icon;item.sdk=m.sdk;item.host103=true;
            item.tabsEnabled=old!=null&&old.tabsEnabled;
            item.tabsJson=old==null?"":old.tabsJson;
            // 新安装的第二套完整皮肤保持停用，用户启用时再确认切换。
            boolean skinHeld=false;
            if(item.enabled&&item.skinExclusive){
                ModuleHost103.ensure(this,reg);
                ModuleRegistry.Item other=ModuleHost103.enabledSkinOther(reg,item.id);
                if(other!=null){item.enabled=false;skinHeld=true;}
            }
            File archive=reg.archive(item);File root=reg.root(item);
            try{
                archive.getParentFile().mkdirs();
                // 第九十八刀：上次失败/已装的 archive 是只读的，复制前先恢复可写并删掉，
                // 否则同 digest 重试 FileOutputStream 直接 Permission denied。
                if(archive.exists()){archive.setWritable(true);
                    if(!archive.delete()&&archive.exists())throw new IOException("无法覆盖旧模块包，请重新导入重试");}
                try(InputStream in=new FileInputStream(tmp);FileOutputStream out=new FileOutputStream(archive)){
                    byte[]b=new byte[8192];for(int n;(n=in.read(b))>=0;)out.write(b,0,n);}
                archive.setReadOnly();
                // 用 archive 重新构造再解包。旧代码 pack 指向 tmp、删 tmp 后才解包，
                // ZipFile(tmp) 必抛 FileNotFoundException。tmp 最后在 finally 删。
                ModulePackage installed=new ModulePackage(archive);
                if(!installed.digest.equals(pack.digest)||!installed.signer.equals(pack.signer))
                    throw new SecurityException("模块包复制后校验不一致");
                // 每次安装都解包覆盖，不因 classes.dex 存在跳过，半成品重装能修回。
                installed.extract(root);
                ModuleVpnService.stopIfOwner(this,item.id);
                ModuleProxy.clearIfOwner(item.id);
                ModuleRuntime.evict(item.id);
                // 第九十九刀：先注册再回调，attach 里 registerSource 同步站表时
                // 能查到本模块启停状态；回调失败在 catch 回滚注册表。
                reg.put(item);
                if(m.entry!=null&&!m.entry.isEmpty()){
                    ModuleEntry e=ModuleRuntime.load(this,reg,item);
                    if(old==null){e.onInstall();e.onEnable();}
                    else if(old.versionCode!=m.versionCode)e.onUpdate(old.versionCode);
                    if(item.enabled&&ModuleRuntime.markReady(item))e.onHostReady();
                }
                ModuleSources.syncSites(this);
                ModuleHost103.refreshShortcuts(this);
                boolean held=skinHeld;
                runOnUiThread(()->{setResult(RESULT_OK);
                    toast(held?"已安装 "+m.name+"（已有皮肤在用，新皮肤先停用，启用时确认切换）"
                        :"已安装 "+m.name);render();});
            }catch(Exception|LinkageError ex){
                ModuleRuntime.evict(item.id);
                // 回滚注册表：全新安装移除条目，换版恢复旧条目，站表随之同步。
                if(old==null){reg.items().removeIf(i->i.id.equals(item.id));reg.save();
                    ModuleSources.removeModule(this,item.id);}
                else reg.put(old);
                ModuleSources.syncSites(this);
                // 清理半成品但保留可重试：全新安装删整个模块目录；换版失败只删新包，
                // 旧版注册表与数据不动；同 digest 重装 archive/root 已完整，保留待重试。
                if(old==null)ModuleRegistry.delete(reg.moduleDir(item.id));
                else if(!sameDigest){ModuleRegistry.delete(archive);ModuleRegistry.delete(root);}
                String stage=sameDigest?"模块「"+m.name+"」重装失败。重新导入同一个 .vpm 即可重试。"
                    :old!=null?"模块「"+m.name+"」安装失败，已保留原来的版本。可以重新导入重试。"
                    :"模块「"+m.name+"」安装失败，未留下半成品。可以重新导入重试。";
                runOnUiThread(()->{render();ModuleErrors.show(this,"安装失败",stage,ex);});
            }finally{tmp.setWritable(true);tmp.delete();}
        }).start();
    }
    /** 第一百零二刀：把清单 detailSlots+handlers 数组拼成 JSON 存注册表，
     *  内容分发/详情插槽直接读声明，不必每次打开 .vpm。无声明存空数组。 */
    private static String declarationsOf(ModuleManifest m){
        try{org.json.JSONObject o=new org.json.JSONObject();
            org.json.JSONArray slots=m.json.optJSONArray("detailSlots");
            org.json.JSONArray handlers=m.json.optJSONArray("handlers");
            o.put("detailSlots",slots==null?new org.json.JSONArray():slots);
            o.put("handlers",handlers==null?new org.json.JSONArray():handlers);
            return o.toString();
        }catch(Exception ex){return "";}
    }
    private void toast(String t){Toast.makeText(this,t,Toast.LENGTH_LONG).show();}
}
