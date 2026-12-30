package com.cfty.tv.modules;
import android.app.Activity;import android.app.AlertDialog;import android.content.*;import android.graphics.Bitmap;import android.graphics.BitmapFactory;import android.graphics.Color;import android.graphics.drawable.GradientDrawable;import android.net.Uri;import android.os.Bundle;import android.view.*;import android.widget.*;
import com.fongmi.vodplus.module.ModuleEntry;
import java.io.*;import java.net.*;import java.util.*;
/** 第九十七刀：模块插件页，红白/黑色跟随天扬应用主题。安装 .vpm 先验签再弹信任确认。 */
public final class TyModuleActivity extends Activity {
    private static final int RED=0xFFEC4141;
    private int BG,CARD,FG,FG2,CHIP,STROKE;private ModuleRegistry reg;private LinearLayout list,chips;
    private Activity host;private boolean light=true;
    private String query="",category="全部",pendingSource="本地导入";
    /** 第一百一十二刀：安装收尾方式——留在列表/关页回仓库/进模块插件 tab。 */
    private static final int FINISH_STAY=0,FINISH_REPO=1,FINISH_TAB=2;
    private final java.util.ArrayDeque<Uri> externalQueue=new java.util.ArrayDeque<>();
    private final java.util.Map<String,Bitmap> icons=new java.util.HashMap<>();
    @Override protected void onCreate(Bundle s){super.onCreate(s);reg=new ModuleRegistry(this);ModuleHost103.ensure(ctx(),reg);palette();applyBarColors();build();if(handleOpenModule(getIntent()))return;if(handleInstallIntent(getIntent()))return;handleExternalInstall(getIntent());}
    /** 第一百零七刀：嵌入天扬应用页 tab 直接显示，不再点卡片进二级页。
     *  本类仍是独立 Activity（vodplus 交接/桌面快捷中转照旧），嵌入时
     *  attachBaseContext 借宿主 Context，文件选择/回调/存活判断委托宿主。 */
    public static TyModuleActivity embed(Activity host){
        TyModuleActivity m=new TyModuleActivity();
        m.host=host;m.attachBaseContext(host);
        m.reg=new ModuleRegistry(host);ModuleHost103.ensure(host,m.reg);m.palette();
        return m;
    }
    private Activity ctx(){return host!=null?host:this;}
    public View embeddedView(){return buildRoot(true);}
    public void refreshEmbedded(){if(list!=null){renderChips();render();}}
    public void forwardActivityResult(int req,int res,Intent data){onActivityResult(req,res,data);}
    @Override public void startActivityForResult(Intent intent,int requestCode){
        if(host!=null)host.startActivityForResult(intent,requestCode);
        else super.startActivityForResult(intent,requestCode);}
    private void uiThread(Runnable r){
        if(host!=null)host.runOnUiThread(r);else super.runOnUiThread(r);}
    @Override public boolean isFinishing(){return host!=null?host.isFinishing():super.isFinishing();}
    @Override public boolean isDestroyed(){return host!=null?host.isDestroyed():super.isDestroyed();}
    @Override public void finish(){if(host==null)super.finish();}
    /** 第一百零七刀：状态栏/导航键栏与本地源同色，图标明暗随主题。 */
    private void applyBarColors(){
        Window window=getWindow();if(window==null)return;
        window.setStatusBarColor(BG);window.setNavigationBarColor(BG);
        View decor=window.getDecorView();int flags=decor.getSystemUiVisibility();
        if(light){flags|=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;}
        else{flags&=~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;flags&=~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;}
        decor.setSystemUiVisibility(flags);
    }
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);if(handleOpenModule(intent))return;if(handleInstallIntent(intent))return;handleExternalInstall(intent);}
    /** 第一百零三刀：桌面快捷中转。页面 Activity 不对外导出，快捷方式先到这里，
     *  模块已卸载/停用提示不崩，正常则直达对应 route 后退出中转页。 */
    private boolean handleOpenModule(Intent intent){
        if(intent==null||!intent.hasExtra("open_module_id"))return false;
        String id=intent.getStringExtra("open_module_id");
        String route=intent.getStringExtra("open_module_route");
        intent.removeExtra("open_module_id");intent.removeExtra("open_module_route");
        ModuleRegistry.Item item=reg.find(id);
        if(item==null||!item.enabled){
            ModuleErrors.show(ctx(),"模块打开失败",
                item==null?"这个模块已卸载，桌面快捷方式已失效，可以长按删除它。"
                    :"模块「"+item.name+"」已停用，先在模块插件页启用。",this::finish);
            return true;}
        Intent page=new Intent(this,TyModulePageActivity.class);
        page.putExtra("id",item.id);page.putExtra("route",route==null?"":route);page.putExtra("instance","");
        startActivity(page);finish();return true;
    }
    /** 第一百刀：接 vodplus://module?url=… 交接。只认 http/https 下载地址，
     *  下载到私有 cache 后走与手动导入同一条验签→信任确认→安装链，不绕过。
     *  第一百零八刀：仓库交接新开的独立列表页只是中转，安装成功/取消/失败
     *  后自动关掉它直接回仓库详情，不再停在重复列表页逐层返回；手动导入
     *  （文件/粘贴链接，FINISH_STAY）不自动关，装完留在列表页。 */
    private boolean handleInstallIntent(Intent intent){
        if(intent==null||intent.getData()==null)return false;
        Uri data=intent.getData();
        if(!"vodplus".equals(data.getScheme())||!"module".equals(data.getHost()))return false;
        String url=data.getQueryParameter("url");
        if(url==null||!(url.startsWith("https://")||url.startsWith("http://"))){
            ModuleErrors.show(ctx(),"安装链接无效","模块安装链接缺少有效的下载地址，未安装。",
                ()->finishInstall(FINISH_REPO));return true;}
        downloadAndTrust(url,"仓库下载",FINISH_REPO);return true;
    }
    /** 第一百零八刀：仓库 vodplus 交接收尾关独立页回仓库；
     *  第一百一十二刀：打开/分享进来的收尾进应用页模块插件 tab
     *  （多文件分享逐个装，装完一个再装下一个）；嵌入 tab 与
     *  手动导入永不关。 */
    private void finishInstall(int mode){
        if(host!=null||!alive())return;
        if(mode==FINISH_REPO)finish();
        else if(mode==FINISH_TAB){
            Uri next=externalQueue.poll();
            if(next!=null)copyAndTrust(next,"分享方式",FINISH_TAB);
            else openModuleTab();
        }
    }
    private void openModuleTab(){
        getSharedPreferences("ty_app_theme",0).edit().putBoolean("module_tab",true).apply();
        Intent app=new Intent(this,com.cfty.tv.app.TyAppActivity.class);
        app.putExtra(com.cfty.tv.app.TyAppActivity.EXTRA_MODULE_TAB,true);
        app.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(app);finish();
    }
    /** 第一百一十二刀：.vpm 打开方式（VIEW content/file/https github）
     *  与本地文件分享（SEND/SEND_MULTIPLE 文件或下载链接文本）。
     *  内容立刻复制进私有 cache 再验签，临时授权消失也不丢；
     *  历史重投单不重复装。验签→信任确认→拒绝降级与手动导入同一条。 */
    private boolean handleExternalInstall(Intent intent){
        if(intent==null||host!=null)return false;
        String action=intent.getAction();
        boolean view=Intent.ACTION_VIEW.equals(action);
        boolean send=Intent.ACTION_SEND.equals(action);
        boolean multi=Intent.ACTION_SEND_MULTIPLE.equals(action);
        if(!view&&!send&&!multi)return false;
        if((intent.getFlags()&Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)!=0)return true;
        java.util.LinkedHashSet<Uri> uris=new java.util.LinkedHashSet<>();
        String text=null;
        if(view&&intent.getData()!=null)uris.add(intent.getData());
        if(send||multi){
            Object stream=intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if(stream instanceof Uri)uris.add((Uri)stream);
            else if(stream instanceof java.util.List)
                for(Object o:(java.util.List<?>)stream)if(o instanceof Uri)uris.add((Uri)o);
            CharSequence cs=intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if(cs!=null)text=cs.toString();
        }
        if(intent.getClipData()!=null)
            for(int i=0;i<intent.getClipData().getItemCount();i++){
                Uri u=intent.getClipData().getItemAt(i).getUri();
                if(u!=null)uris.add(u);}
        setIntent(new Intent());
        if(uris.isEmpty()){
            String url=extractHttpUrl(text);
            if(url!=null){downloadAndTrust(url,"分享链接",FINISH_TAB);return true;}
            ModuleErrors.show(ctx(),"不是模块包",
                "分享过来的不是 .vpm 模块文件，也没有 http/https 下载链接，未安装。",
                ()->finishInstall(FINISH_TAB));
            return true;
        }
        java.util.List<Uri> list=new ArrayList<>(uris);
        for(int i=1;i<list.size();i++)externalQueue.add(list.get(i));
        Uri first=list.get(0);
        String scheme=first.getScheme();
        if("http".equals(scheme)||"https".equals(scheme))
            downloadAndTrust(first.toString(),"打开链接",FINISH_TAB);
        else copyAndTrust(first,view?"打开方式":"分享方式",FINISH_TAB);
        return true;
    }
    private static String extractHttpUrl(String text){
        if(text==null)return null;
        java.util.regex.Matcher m=java.util.regex.Pattern
            .compile("https?://[^\\s\"'<>]+").matcher(text);
        return m.find()?m.group():null;
    }
    /** 打开/分享/文件选择共用：复制进私有 cache（200MB 上限）后验签。 */
    private void copyAndTrust(Uri uri,String source,int mode){
        pendingSource=source;
        new Thread(()->{
            File tmp=new File(getCacheDir(),"install-"+System.currentTimeMillis()+".vpm");
            try{
                long total=0;
                try(InputStream in=getContentResolver().openInputStream(uri);
                    FileOutputStream out=new FileOutputStream(tmp)){
                    if(in==null)throw new IOException("读不到分享过来的文件");
                    byte[]b=new byte[8192];int n;
                    while((n=in.read(b))>=0){total+=n;
                        if(total>200L*1024*1024)throw new IOException("模块包超过 200MB，已停止读取");
                        out.write(b,0,n);}}
                ModulePackage pack=new ModulePackage(tmp);pack.manifest.requireCurrentSdk();
                uiThread(()->{if(alive())trust(tmp,pack,mode);else tmp.delete();});
            }catch(Exception ex){tmp.delete();ui(()->ModuleErrors.show(ctx(),"验签失败",
                ModuleErrors.describe("模块包没有通过校验，未安装。文件可能已损坏，或不是有效的 .vpm 模块包。",ex),
                ()->finishInstall(mode)));}
        }).start();
    }
    /** 第一百零五刀：下载链接与仓库交接共用——下载到私有 cache 后
     *  走同一条验签→信任确认→安装链，不绕过。 */
    private void downloadAndTrust(String url,String source,int mode){
        pendingSource=source;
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
                uiThread(()->{if(alive())trust(tmp,pack,mode);else tmp.delete();});
            }catch(Exception ex){tmp.delete();ui(()->ModuleErrors.show(ctx(),"下载或验签失败",
                ModuleErrors.describe("模块没有下载成功或没有通过校验，未安装。可以检查网络后在仓库里重新点安装。",ex),
                ()->finishInstall(mode)));}
        }).start();
    }
    @Override protected void onResume(){super.onResume();if(list!=null){renderChips();render();}}
    /** 第一百零六刀：异步回调统一守卫——页面已退出/销毁时不再弹
     *  Dialog/Toast、不再启动页面，防 BadTokenException 崩溃。 */
    private boolean alive(){return !isFinishing()&&!isDestroyed();}
    private void ui(Runnable r){uiThread(()->{if(alive())r.run();});}
    private void palette(){light=getSharedPreferences("ty_app_theme",0).getBoolean("light",true);
        if(light){BG=0xFFF7F7F9;CARD=Color.WHITE;FG=0xFF222222;FG2=0xFF777777;CHIP=0xFFF0F0F2;STROKE=0xFFE3E3E8;}
        else{BG=0xFF23232E;CARD=0xFF33333F;FG=Color.WHITE;FG2=0xFFAAAAAA;CHIP=0xFF3D3D4A;STROKE=0xFF444452;}}
    private int dp(int v){return (int)(v*getResources().getDisplayMetrics().density+0.5f);}
    private TextView text(String t,int sp,int color,boolean bold){TextView v=new TextView(ctx());v.setText(t);v.setTextSize(sp);v.setTextColor(color);if(bold)v.setTypeface(null,android.graphics.Typeface.BOLD);return v;}
    private GradientDrawable bg(int color,int r){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(r));d.setStroke(dp(1),STROKE);return d;}
    /** 第一百零五刀：按钮边角圆滑——默认 Button 自带 elevation 与
     *  stateListAnimator，阴影是方角月牙、压在圆角背景上显粗糙。
     *  全部模块控件统一去阴影、按圆角裁剪（clipToOutline）。 */
    private void smooth(View v,int radiusDp){
        v.setElevation(0);v.setStateListAnimator(null);
        final int r=dp(radiusDp);
        v.setOutlineProvider(new ViewOutlineProvider(){
            @Override public void getOutline(View view,android.graphics.Outline outline){
                outline.setRoundRect(0,0,view.getWidth(),view.getHeight(),r);}});
        v.setClipToOutline(true);
    }
    private void build(){
        ScrollView scroll=new ScrollView(ctx());scroll.setBackgroundColor(BG);
        scroll.addView(buildRoot(false));
        setContentView(scroll);render();
    }
    private LinearLayout buildRoot(boolean embedded){
        LinearLayout root=new LinearLayout(ctx());root.setOrientation(LinearLayout.VERTICAL);
        if(!embedded)root.setPadding(dp(18),dp(36),dp(18),dp(28));
        if(!embedded){TextView title=text("模块插件",26,FG,true);title.setGravity(Gravity.CENTER);root.addView(title);}
        TextView sub=text("导入 .vpm 模块，验签通过后确认发布者指纹再安装。模块与应用同权限，只装可信来源。点模块打开，点 ⋮ 管理，长按看详情。",13,FG2,false);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);lp.bottomMargin=dp(16);root.addView(sub,lp);
        Button install=new Button(ctx());install.setText("导入模块 .vpm");install.setTextColor(Color.WHITE);install.setBackground(bg(RED,12));smooth(install,12);
        install.setOnClickListener(v->showInstallChoices());
        root.addView(install,new LinearLayout.LayoutParams(-1,dp(52)));
        EditText search=new EditText(ctx());search.setHint("搜索模块");search.setSingleLine(true);
        search.setTextColor(FG);search.setHintTextColor(FG2);search.setBackground(bg(CARD,12));smooth(search,12);
        search.setPadding(dp(14),0,dp(14),0);
        search.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence c,int a,int b,int d){}
            public void onTextChanged(CharSequence c,int a,int b,int d){query=c.toString().trim();render();}
            public void afterTextChanged(android.text.Editable e){}});
        LinearLayout.LayoutParams slp=new LinearLayout.LayoutParams(-1,dp(48));slp.topMargin=dp(12);
        root.addView(search,slp);
        HorizontalScrollView hsv=new HorizontalScrollView(ctx());hsv.setHorizontalScrollBarEnabled(false);
        chips=new LinearLayout(ctx());chips.setOrientation(LinearLayout.HORIZONTAL);hsv.addView(chips);
        LinearLayout.LayoutParams hlp=new LinearLayout.LayoutParams(-1,-2);hlp.topMargin=dp(10);
        root.addView(hsv,hlp);renderChips();
        list=new LinearLayout(ctx());list.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams llp=new LinearLayout.LayoutParams(-1,-2);llp.topMargin=dp(16);root.addView(list,llp);
        render();return root;
    }
    /** 第一百零五刀：标签跟随模块——按已装模块 manifest 声明的
     *  kind（逗号多值）+ categories/tags 动态生成，装什么种类出什么
     *  标签、没模块的标签不显示；已知声明映射中文，未知原样显示。 */
    private static final String[] LABEL_ORDER={"内容源","爬虫","皮肤","界面","工具","系统",
        "处理器","音乐","影视","直播","字幕","弹幕","小说","漫画","游戏","壁纸","字体",
        "浏览器","播放器","下载","搜索","仓库","AI","VPN","代理","原生","其他"};
    private String labelOf(String raw){
        switch(raw.trim().toLowerCase(java.util.Locale.ROOT)){
            case "engine":case "source":case "vod":return "内容源";
            case "crawler":case "spider":return "爬虫";
            case "skin":case "theme":return "皮肤";
            case "ui":case "page":return "界面";
            case "tool":case "tools":case "utility":return "工具";
            case "system":return "系统";
            case "handler":return "处理器";
            case "music":case "audio":return "音乐";
            case "video":case "movie":return "影视";
            case "live":return "直播";
            case "subtitle":case "subtitles":return "字幕";
            case "danmaku":return "弹幕";
            case "book":case "novel":return "小说";
            case "comic":case "manga":return "漫画";
            case "game":return "游戏";
            case "wallpaper":return "壁纸";
            case "font":return "字体";
            case "browser":return "浏览器";
            case "player":return "播放器";
            case "download":return "下载";
            case "search":return "搜索";
            case "repo":case "market":case "store":return "仓库";
            case "ai":return "AI";
            case "vpn":return "VPN";
            case "proxy":return "代理";
            case "native":return "原生";
            default:String t=raw.trim();return t.length()>12?t.substring(0,12):t;
        }
    }
    private java.util.List<String> labelsOf(ModuleRegistry.Item item){
        java.util.LinkedHashSet<String> out=new java.util.LinkedHashSet<>();
        if(item.skinExclusive)out.add("皮肤");
        for(String src:new String[]{item.kind,item.categories}){
            if(src==null)continue;
            for(String part:src.split(",")){
                if(part.trim().isEmpty())continue;
                String label=labelOf(part);
                if(!label.isEmpty())out.add(label);
            }
        }
        if(out.isEmpty())out.add("其他");
        return new ArrayList<>(out);
    }
    private java.util.List<String> allLabels(){
        java.util.LinkedHashSet<String> found=new java.util.LinkedHashSet<>();
        for(ModuleRegistry.Item item:reg.items())found.addAll(labelsOf(item));
        java.util.List<String> out=new ArrayList<>();
        for(String known:LABEL_ORDER)if(found.remove(known))out.add(known);
        out.addAll(found);
        return out;
    }
    private void renderChips(){
        if(chips==null)return;chips.removeAllViews();
        java.util.List<String> labels=allLabels();
        if(!"全部".equals(category)&&!labels.contains(category))category="全部";
        java.util.List<String> all=new ArrayList<>();
        all.add("全部");all.addAll(labels);
        for(String c:all){
            boolean sel=c.equals(category);
            Button b=btn(c,sel?RED:CHIP,sel?Color.WHITE:FG);
            b.setSingleLine(true);b.setMaxLines(1);
            b.setOnClickListener(v->{category=c;renderChips();render();});
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,dp(40));
            lp.rightMargin=dp(8);chips.addView(b,lp);
        }
    }
    private View iconView(ModuleRegistry.Item item){
        int size=dp(48);
        Bitmap bmp=icons.get(item.id);
        if(bmp==null&&item.icon!=null&&!item.icon.isEmpty()
                &&!item.icon.startsWith("http://")&&!item.icon.startsWith("https://")){
            try{File f=new File(reg.root(item),item.icon);
                if(f.isFile())bmp=BitmapFactory.decodeFile(f.getPath());}catch(Throwable ignored){}
            if(bmp!=null)icons.put(item.id,bmp);
        }
        if(bmp!=null){ImageView iv=new ImageView(ctx());iv.setImageBitmap(bmp);smooth(iv,12);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setLayoutParams(new LinearLayout.LayoutParams(size,size));return iv;}
        TextView tv=text(item.name==null||item.name.isEmpty()?"模":item.name.substring(0,1),20,Color.WHITE,true);
        tv.setGravity(Gravity.CENTER);tv.setBackground(bg(item.enabled?RED:0xFF999999,12));smooth(tv,12);
        tv.setLayoutParams(new LinearLayout.LayoutParams(size,size));return tv;
    }
    private void openModule(ModuleRegistry.Item item){if(!alive())return;
        if(!item.enabled){toast("模块「"+item.name+"」已停用，点 ⋮ 可启用");return;}
        Intent i=new Intent(this,TyModulePageActivity.class);
        i.putExtra("id",item.id);i.putExtra("route",item.desktopRoute==null?"":item.desktopRoute);
        startActivity(i);
    }
    private void render(){
        if(list==null)return;
        list.removeAllViews();
        java.util.List<ModuleRegistry.Item> shown=new ArrayList<>();
        for(ModuleRegistry.Item item:reg.items()){
            if(!"全部".equals(category)&&!labelsOf(item).contains(category))continue;
            if(!query.isEmpty()){
                String hay=(item.name+" "+item.id+" "+item.developer+" "+item.kind
                    +" "+item.categories+" "+labelsOf(item)).toLowerCase();
                if(!hay.contains(query.toLowerCase()))continue;
            }
            shown.add(item);
        }
        if(shown.isEmpty()){
            list.addView(text(reg.items().isEmpty()?"还没有安装模块":"没有符合的模块",15,FG2,false));
            return;
        }
        for(ModuleRegistry.Item item:shown){
            LinearLayout card=new LinearLayout(ctx());card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setBackground(bg(CARD,14));smooth(card,14);card.setPadding(dp(14),dp(12),dp(8),dp(12));
            card.addView(iconView(item));
            LinearLayout col=new LinearLayout(ctx());col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams colLp=new LinearLayout.LayoutParams(0,-2,1);
            colLp.leftMargin=dp(12);card.addView(col,colLp);
            TextView name=text(item.name,16,FG,true);
            name.setSingleLine(true);name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col.addView(name);
            String mark=item.id.equals(ModuleHost103.defaultHomeId(ctx()))?" · 默认首页":"";
            java.util.List<String> labels=labelsOf(item);
            String labelText=labels.get(0)+(labels.size()>1?" · "+labels.get(1):"");
            TextView sub=text("版本 "+item.version+" · "+(item.enabled?"已启用":"已停用")
                +" · "+labelText+mark,12,FG2,false);
            sub.setSingleLine(true);sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col.addView(sub);
            Button more=btn("⋮",CARD,FG2);more.setTextSize(20);
            more.setOnClickListener(v->showMenu(item));
            card.addView(more,new LinearLayout.LayoutParams(dp(44),dp(48)));
            card.setOnClickListener(v->openModule(item));
            card.setOnLongClickListener(v->{showDetail(item);return true;});
            LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(-1,-2);
            clp.bottomMargin=dp(10);list.addView(card,clp);
        }
    }
    /** 第一百零四刀：⋮ 菜单收开关与操作，列表行保持简洁。 */
    private void showMenu(ModuleRegistry.Item item){if(!alive())return;
        ScrollView scroll=new ScrollView(ctx());
        LinearLayout box=new LinearLayout(ctx());box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20),dp(8),dp(20),dp(8));scroll.addView(box);
        LinearLayout switchRow=new LinearLayout(ctx());switchRow.setOrientation(LinearLayout.HORIZONTAL);
        switchRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView label=text(item.enabled?"已启用":"已停用",15,FG,false);
        switchRow.addView(label,new LinearLayout.LayoutParams(0,-2,1));
        Switch sw=new Switch(ctx());sw.setChecked(item.enabled);
        switchRow.addView(sw);
        box.addView(switchRow,new LinearLayout.LayoutParams(-1,dp(48)));
        AlertDialog dialog=new AlertDialog.Builder(ctx()).setTitle(item.name).setView(scroll)
            .setPositiveButton("关闭",null).create();
        sw.setOnCheckedChangeListener((v,checked)->{dialog.dismiss();toggle(item);});
        addAction(box,"打开",()->{dialog.dismiss();openModule(item);});
        addAction(box,"详情",()->{dialog.dismiss();showDetail(item);});
        addAction(box,"添加到桌面",()->{dialog.dismiss();addDesktop(item);});
        addAction(box,"分享模块",()->{dialog.dismiss();share(item);});
        addAction(box,"卸载",()->{dialog.dismiss();confirmDelete(item);});
        ModuleDialogs.show(dialog);
    }

    /** 第一百零六刀：安装二选一——系统文件管理器/仓库或下载链接。
     *  内置文件管理器已去掉（异步扫描后页面销毁弹 Dialog 崩溃，
     *  且与系统选择器重复）。 */
    private void showInstallChoices(){if(!alive())return;
        ScrollView scroll=new ScrollView(ctx());
        LinearLayout box=new LinearLayout(ctx());box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20),dp(8),dp(20),dp(8));scroll.addView(box);
        AlertDialog dialog=new AlertDialog.Builder(ctx()).setTitle("导入模块")
            .setView(scroll).setNegativeButton("取消",null).create();
        addAction(box,"系统文件管理器",()->{dialog.dismiss();
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);startActivityForResult(i,9701);});
        addAction(box,"仓库或下载链接",()->{dialog.dismiss();showRepoOrLink();});
        ModuleDialogs.show(dialog);
    }
    private void showRepoOrLink(){if(!alive())return;
        ScrollView scroll=new ScrollView(ctx());
        LinearLayout box=new LinearLayout(ctx());box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20),dp(8),dp(20),dp(8));scroll.addView(box);
        AlertDialog dialog=new AlertDialog.Builder(ctx()).setTitle("仓库或下载链接")
            .setView(scroll).setNegativeButton("取消",null).create();
        addAction(box,"打开插件仓库",()->{dialog.dismiss();openRepoModule();});
        addAction(box,"粘贴下载链接",()->{dialog.dismiss();showLinkInput();});
        ModuleDialogs.show(dialog);
    }
    private void openRepoModule(){
        ModuleRegistry.Item repo=null;
        for(ModuleRegistry.Item item:reg.items()){
            String name=item.name==null?"":item.name;
            if("org.vodplus.repohub".equals(item.id)||name.contains("插件仓库")
                    ||name.contains("插件市场")){repo=item;break;}
        }
        if(repo==null){toast("还没装插件仓库模块，先导入仓库 .vpm 再用");return;}
        openModule(repo);
    }
    private void showLinkInput(){if(!alive())return;
        EditText input=new EditText(ctx());
        input.setHint("粘贴 http/https .vpm 下载链接");
        input.setSingleLine(false);input.setTextColor(FG);input.setHintTextColor(FG2);
        input.setBackground(bg(CARD,12));smooth(input,12);
        input.setPadding(dp(14),dp(12),dp(14),dp(12));
        try{android.content.ClipboardManager cm=(android.content.ClipboardManager)
                getSystemService(CLIPBOARD_SERVICE);
            if(cm!=null&&cm.hasPrimaryClip()){
                CharSequence clip=cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                if(clip!=null&&(clip.toString().trim().startsWith("http://")
                        ||clip.toString().trim().startsWith("https://")))
                    input.setText(clip.toString().trim());
            }}catch(Throwable ignored){}
        LinearLayout box=new LinearLayout(ctx());box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20),dp(8),dp(20),dp(8));box.addView(input);
        ModuleDialogs.show(new AlertDialog.Builder(ctx()).setTitle("下载链接").setView(box)
            .setNegativeButton("取消",null)
            .setPositiveButton("下载并安装",(d,w)->{
                String url=input.getText().toString().trim();
                if(!(url.startsWith("https://")||url.startsWith("http://"))){
                    ModuleErrors.show(ctx(),"链接无效",
                        "只认 http/https 下载链接，未安装。",(Runnable)null);return;}
                downloadAndTrust(url,"下载链接",FINISH_STAY);
            }));
    }
    private void addAction(LinearLayout box,String label,Runnable action){
        Button b=btn(label,CHIP,FG);
        b.setOnClickListener(v->action.run());
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(48));lp.topMargin=dp(10);
        box.addView(b,lp);
    }
    private void addDesktop(ModuleRegistry.Item item){
        new Thread(()->{if(ModuleHost103.tabsOf(item).isEmpty()&&item.enabled){
                try{ModuleRuntime.load(ctx(),reg,item);}catch(Exception|LinkageError ignored){}}
            ui(()->ModuleHost103.requestDesktopShortcut(ctx(),reg,item));}).start();
    }
    private void share(ModuleRegistry.Item item){if(!alive())return;
        try{
            File archive=reg.archive(item);
            Uri uri=androidx.core.content.FileProvider.getUriForFile(this,
                getPackageName()+".provider",archive);
            Intent send=new Intent(Intent.ACTION_SEND);
            send.setType("application/octet-stream");
            send.putExtra(Intent.EXTRA_STREAM,uri);
            send.putExtra(Intent.EXTRA_SUBJECT,item.name+" "+item.version);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send,"分享模块"));
        }catch(Exception ex){ModuleErrors.show(ctx(),"分享失败","模块包分享不出去。",ex);}
    }
    private String entryLabel(String pos){
        switch(pos==null?"":pos){
            case "hidden":return "隐藏";
            case "vod":return "点播站源";
            case "bottom":return "底栏标签";
            default:return "更多菜单";
        }
    }
    private void chooseEntry(ModuleRegistry.Item item){if(!alive())return;
        boolean hasTabs=!ModuleHost103.tabsOf(item).isEmpty();
        java.util.List<String> labels=new ArrayList<>(java.util.Arrays.asList(
            "隐藏（只在模块列表）","更多菜单（长按底栏「应用」）","点播站源"));
        java.util.List<String> values=new ArrayList<>(java.util.Arrays.asList("hidden","more","vod"));
        if(hasTabs){labels.add("底栏标签（长按底栏「应用」）");values.add("bottom");}
        String current=item.effectiveEntryPos();
        for(int i=0;i<labels.size();i++)
            if(values.get(i).equals(current))labels.set(i,"✓ "+labels.get(i));
        ModuleDialogs.show(new AlertDialog.Builder(ctx()).setTitle("入口位置")
            .setItems(labels.toArray(new String[0]),(d,which)->{
                item.entryPos=values.get(which);
                item.tabsEnabled="bottom".equals(item.entryPos);
                reg.save();ModuleSources.syncSites(ctx());
                toast("入口位置："+entryLabel(item.entryPos));render();
            }).setNegativeButton("取消",null));
    }
    private Button btn(String t,int color,int fg){Button b=new Button(ctx());b.setText(t);b.setTextColor(fg);
        b.setBackground(bg(color,10));b.setTextSize(14);b.setMaxLines(2);
        b.setPadding(dp(12),dp(6),dp(12),dp(6));b.setAllCaps(false);smooth(b,10);return b;}
    /** 第一百零三刀：长按详情加操作——皮肤设/取消默认首页、添加到桌面、
     *  底栏标签开关（文案写清长按底栏「应用」打开，底栏五格已满不加第 6 格）。 */
    /** 第一百零四刀：详情照影视➕信息层级——简介/开发者/版本/架构/来源，
     *  id 与指纹收进「技术信息」二级；没声明底栏标签的模块不显示开关。 */
    private void showDetail(ModuleRegistry.Item item){if(!alive())return;
        ModuleHost103.ensure(ctx(),reg);
        StringBuilder msg=new StringBuilder();
        msg.append(item.description==null||item.description.isEmpty()?"暂无简介":item.description);
        msg.append("\n\n开发者\n").append(item.developer==null||item.developer.isEmpty()?"未知":item.developer);
        msg.append("\n\n版本\n").append(item.version).append(" · ").append(item.enabled?"已启用":"已停用");
        msg.append("\n\n架构\n").append(item.abi==null||item.abi.isEmpty()?"未知":item.abi);
        msg.append("\n\n来源\n").append(item.source==null||item.source.isEmpty()?"本地导入":item.source);
        if(item.website!=null&&!item.website.isEmpty())
            msg.append("\n\n主页\n").append(item.website);
        ScrollView scroll=new ScrollView(ctx());
        LinearLayout box=new LinearLayout(ctx());box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20),dp(8),dp(20),dp(8));scroll.addView(box);
        box.addView(text(msg.toString(),14,FG,false));
        AlertDialog dialog=new AlertDialog.Builder(ctx()).setTitle(item.name).setView(scroll)
            .setPositiveButton("关闭",null).create();
        addAction(box,"入口位置："+entryLabel(item.effectiveEntryPos()),
            ()->{dialog.dismiss();chooseEntry(item);});
        if(item.skinExclusive){
            boolean isDefault=item.id.equals(ModuleHost103.defaultHomeId(ctx()));
            Button home=btn(isDefault?"取消默认首页":"设为默认首页",CHIP,FG);
            home.setEnabled(item.enabled||isDefault);
            home.setOnClickListener(v->{ModuleHost103.setDefaultHomeId(ctx(),isDefault?"":item.id);
                toast(isDefault?"已恢复官方首页":"已设为默认首页");
                dialog.dismiss();render();});
            LinearLayout.LayoutParams hlp=new LinearLayout.LayoutParams(-1,dp(48));hlp.topMargin=dp(10);
            box.addView(home,hlp);
            if(!item.enabled&&!isDefault)
                box.addView(text("皮肤已停用，先启用再设为默认首页。",12,FG2,false));
        }
        // 只有真声明了底栏标签才显示开关；还没加载确认过的先后台确认再刷新详情。
        if(!ModuleHost103.tabsOf(item).isEmpty()){
            Button tabs=btn("底栏标签："+(item.tabsEnabled?"已开启":"已关闭"),CHIP,FG);
            tabs.setOnClickListener(v->{dialog.dismiss();toggleTabs(item);});
            LinearLayout.LayoutParams tlp=new LinearLayout.LayoutParams(-1,dp(48));tlp.topMargin=dp(10);
            box.addView(tabs,tlp);
            box.addView(text("开启后长按底栏「应用」打开。",12,FG2,false));
        }else if(item.enabled&&!item.tabsKnown){
            new Thread(()->{try{ModuleRuntime.load(ctx(),reg,item);}catch(Exception|LinkageError ignored){}
                ui(()->{if(dialog.isShowing()&&!ModuleHost103.tabsOf(item).isEmpty()){
                    dialog.dismiss();showDetail(item);}});}).start();
        }
        addAction(box,"添加到桌面",()->{dialog.dismiss();addDesktop(item);});
        addAction(box,"分享模块",()->{dialog.dismiss();share(item);});
        addAction(box,"技术信息",()->{
            String tech="模块 ID\n"+item.id+"\n\n类型\n"+item.kind
                +"\n\n发布者指纹\n"+item.signer;
            ModuleDialogs.show(new AlertDialog.Builder(ctx()).setTitle("技术信息").setMessage(tech)
                .setPositiveButton("关闭",null));
        });
        ModuleDialogs.show(dialog);
    }
    private void toggleTabs(ModuleRegistry.Item item){
        if(item.tabsEnabled){item.tabsEnabled=false;if("bottom".equals(item.entryPos))item.entryPos="more";reg.save();toast("已关闭底栏标签");return;}
        if(!item.enabled){toast("模块已停用，先启用再开底栏标签");return;}
        new Thread(()->{try{ModuleRuntime.load(ctx(),reg,item);
                if(ModuleHost103.tabsOf(item).isEmpty()){
                    ui(()->render());return;}
                item.tabsEnabled=true;item.entryPos="bottom";reg.save();
                ui(()->toast("已开启底栏标签，长按底栏「应用」打开"));}
            catch(Exception|LinkageError ex){ui(()->ModuleErrors.show(ctx(),"开启失败",
                "模块「"+item.name+"」加载失败，底栏标签未开启。",ex));}}).start();
    }
    private void toggle(ModuleRegistry.Item item){if(!alive())return;
        ModuleHost103.ensure(ctx(),reg);
        // 第一百零三刀皮肤互斥：启用第二套皮肤先确认切换并停用旧皮肤。
        if(!item.enabled&&item.skinExclusive){
            ModuleRegistry.Item other=ModuleHost103.enabledSkinOther(reg,item.id);
            if(other!=null){
                ModuleDialogs.show(new AlertDialog.Builder(ctx()).setTitle("切换皮肤")
                    .setMessage("完整皮肤同时只能启用一套。启用「"+item.name
                        +"」将停用当前皮肤「"+other.name+"」"
                        +(other.id.equals(ModuleHost103.defaultHomeId(ctx()))
                            ?"，默认首页随之转移到新皮肤。":"，默认首页保持不变。"))
                    .setNegativeButton("取消",null)
                    .setPositiveButton("切换并启用",(d,w)->doToggle(item,other))
                    );
                return;
            }
        }
        doToggle(item,null);
    }
    private void doToggle(ModuleRegistry.Item item,ModuleRegistry.Item disableOther){
        new Thread(()->{try{
            if(disableOther!=null){
                try{ModuleRuntime.load(ctx(),reg,disableOther).onDisable();}
                catch(Exception|LinkageError ignored){}
                disableOther.enabled=false;
                ModuleVpnService.stopIfOwner(ctx(),disableOther.id);
                ModuleProxy.clearIfOwner(disableOther.id);
                ModuleRuntime.clearReady(disableOther.id);ModuleEngines.evictModule(disableOther.id);
                if(disableOther.id.equals(ModuleHost103.defaultHomeId(ctx())))
                    ModuleHost103.setDefaultHomeId(ctx(),item.id);
            }
            ModuleEntry e=ModuleRuntime.load(ctx(),reg,item);
            if(item.enabled){try{e.stopProxy();}catch(Throwable ignored){}
                e.onDisable();item.enabled=false;reg.save();
                ModuleVpnService.stopIfOwner(ctx(),item.id);
                ModuleProxy.clearIfOwner(item.id);
                ModuleRuntime.clearReady(item.id);ModuleEngines.evictModule(item.id);
                ModuleSources.syncSites(ctx());}
            else{e.onEnable();item.enabled=true;reg.save();ModuleSources.syncSites(ctx());
                try{e.onProxyEnabled();}catch(Throwable ignored){}
                if(ModuleRuntime.markReady(item))e.onHostReady();}
            ModuleHost103.refreshShortcuts(ctx());
            ui(this::render);}
            catch(Exception|LinkageError ex){ui(()->ModuleErrors.show(ctx(),"启停失败",
                "模块「"+item.name+"」"+(item.enabled?"停用":"启用")+"失败，状态未改变。",ex));}}).start();
    }
    private void confirmDelete(ModuleRegistry.Item item){if(!alive())return;
        ModuleDialogs.show(new AlertDialog.Builder(ctx()).setTitle("卸载模块").setMessage("卸载「"+item.name+"」并删除它的数据？")
            .setNegativeButton("取消",null).setPositiveButton("卸载",(d,w)->{
                new Thread(()->{Throwable error=null;
                    try{ModuleEntry e=ModuleRuntime.load(ctx(),reg,item);
                        if(item.enabled)e.onDisable();e.onUninstall();e.close();}
                    catch(Exception|LinkageError ex){error=ex;}
                    ModuleVpnService.stopIfOwner(ctx(),item.id);
                    ModuleProxy.clearIfOwner(item.id);
                    if(item.id.equals(ModuleHost103.defaultHomeId(ctx())))
                        ModuleHost103.setDefaultHomeId(ctx(),"");
                    ModuleRuntime.evict(item.id);ModuleSources.removeModule(ctx(),item.id);
                    ModuleHost103.refreshShortcuts(ctx());
                    reg.remove(item);ModuleSources.syncSites(ctx());Throwable shown=error;
                    ui(()->{renderChips();render();if(shown!=null)ModuleErrors.show(ctx(),"卸载回调失败",
                        "模块「"+item.name+"」已卸载并删除数据，但它的卸载回调执行失败。",shown);});}).start();
            }));
    }
    @Override protected void onActivityResult(int req,int res,Intent data){
        super.onActivityResult(req,res,data);
        if(req!=9701||res!=RESULT_OK||data==null||data.getData()==null)return;
        copyAndTrust(data.getData(),"本地导入",FINISH_STAY);
    }
    private void trust(File tmp,ModulePackage pack,int mode){if(!alive()){tmp.delete();return;}
        ModuleManifest m=pack.manifest;ModuleRegistry.Item old=reg.find(m.id);
        String msg=m.name+" "+m.version+"\n"+m.id+" · "+m.kind+"\n发布者指纹\n"+pack.signer+"\n\n模块与应用同权限运行，只装可信来源。";
        if(old!=null&&!old.signer.equals(pack.signer)&&!pack.signer.equals(pack.previousSigner))msg+="\n\n警告：与已安装版发布者不同！";
        if(old!=null&&m.versionCode<old.versionCode){tmp.delete();
            ModuleErrors.show(ctx(),"拒绝降级安装","已安装版本 "+old.version+"（"+old.versionCode+"），"
                +"导入版本 "+m.version+"（"+m.versionCode+"）更低，未安装。",
                ()->finishInstall(mode));return;}
        ModuleDialogs.show(new AlertDialog.Builder(ctx()).setTitle("确认安装模块").setMessage(msg)
            .setNegativeButton("取消",(d,w)->{tmp.delete();finishInstall(mode);})
            .setOnCancelListener(d->{tmp.delete();finishInstall(mode);})
            .setPositiveButton("信任并安装",(d,w)->install(tmp,pack,mode)));
    }
    private void install(File tmp,ModulePackage pack,int mode){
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
            item.description=m.description;item.developer=m.developer;item.abi=m.abi;
            item.website=m.website==null?"":m.website.toString();
            item.source=old!=null&&old.source!=null&&!old.source.isEmpty()?old.source:pendingSource;
            item.entryPos=old==null?"":old.entryPos;
            item.tabsKnown=old!=null&&old.tabsKnown;item.host104=true;
            item.categories=categoriesOf(m);item.host105=true;
            item.tabsJson=old==null?"":old.tabsJson;
            // 新安装的第二套完整皮肤保持停用，用户启用时再确认切换。
            boolean skinHeld=false;
            if(item.enabled&&item.skinExclusive){
                ModuleHost103.ensure(ctx(),reg);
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
                ModuleVpnService.stopIfOwner(ctx(),item.id);
                ModuleProxy.clearIfOwner(item.id);
                ModuleRuntime.evict(item.id);
                // 第九十九刀：先注册再回调，attach 里 registerSource 同步站表时
                // 能查到本模块启停状态；回调失败在 catch 回滚注册表。
                reg.put(item);
                if(m.entry!=null&&!m.entry.isEmpty()){
                    ModuleEntry e=ModuleRuntime.load(ctx(),reg,item);
                    if(old==null){e.onInstall();e.onEnable();}
                    else if(old.versionCode!=m.versionCode)e.onUpdate(old.versionCode);
                    if(item.enabled&&ModuleRuntime.markReady(item))e.onHostReady();
                }
                ModuleSources.syncSites(ctx());
                ModuleHost103.refreshShortcuts(ctx());
                boolean held=skinHeld;
                ui(()->{setResult(RESULT_OK);
                    toast(held?"已安装 "+m.name+"（已有皮肤在用，新皮肤先停用，启用时确认切换）"
                        :"已安装 "+m.name);renderChips();render();
                    finishInstall(mode);});
            }catch(Exception|LinkageError ex){
                ModuleRuntime.evict(item.id);
                // 回滚注册表：全新安装移除条目，换版恢复旧条目，站表随之同步。
                if(old==null){reg.items().removeIf(i->i.id.equals(item.id));reg.save();
                    ModuleSources.removeModule(ctx(),item.id);}
                else reg.put(old);
                ModuleSources.syncSites(ctx());
                // 清理半成品但保留可重试：全新安装删整个模块目录；换版失败只删新包，
                // 旧版注册表与数据不动；同 digest 重装 archive/root 已完整，保留待重试。
                if(old==null)ModuleRegistry.delete(reg.moduleDir(item.id));
                else if(!sameDigest){ModuleRegistry.delete(archive);ModuleRegistry.delete(root);}
                String stage=sameDigest?"模块「"+m.name+"」重装失败。重新导入同一个 .vpm 即可重试。"
                    :old!=null?"模块「"+m.name+"」安装失败，已保留原来的版本。可以重新导入重试。"
                    :"模块「"+m.name+"」安装失败，未留下半成品。可以重新导入重试。";
                ui(()->{render();ModuleErrors.show(ctx(),"安装失败",
                    ModuleErrors.describe(stage,ex),()->finishInstall(mode));});
            }finally{tmp.setWritable(true);tmp.delete();}
        }).start();
    }
    /** 第一百零二刀：把清单 detailSlots+handlers 数组拼成 JSON 存注册表，
     *  内容分发/详情插槽直接读声明，不必每次打开 .vpm。无声明存空数组。 */
    /** 第一百零五刀：manifest categories/tags 数组拼逗号串落盘，标签动态生成用。 */
    private static String categoriesOf(ModuleManifest m){
        StringBuilder out=new StringBuilder();
        for(String field:new String[]{"categories","tags"}){
            org.json.JSONArray arr=m.json.optJSONArray(field);
            if(arr==null)continue;
            for(int i=0;i<arr.length();i++){
                String v=arr.optString(i,"").trim();
                if(v.isEmpty())continue;
                if(out.length()>0)out.append(",");
                out.append(v);
            }
        }
        return out.toString();
    }
    private static String declarationsOf(ModuleManifest m){
        try{org.json.JSONObject o=new org.json.JSONObject();
            org.json.JSONArray slots=m.json.optJSONArray("detailSlots");
            org.json.JSONArray handlers=m.json.optJSONArray("handlers");
            o.put("detailSlots",slots==null?new org.json.JSONArray():slots);
            o.put("handlers",handlers==null?new org.json.JSONArray():handlers);
            return o.toString();
        }catch(Exception ex){return "";}
    }
    private void toast(String t){if(alive())Toast.makeText(ctx(),t,Toast.LENGTH_LONG).show();}
}
