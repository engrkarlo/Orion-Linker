package io.github.engrkarlo.orionbridge;

import com.google.gson.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import javax.imageio.ImageIO;

/** Render work is on one independent bounded worker; no asset/network reads in gameplay ticks. */
final class OrionRender implements AutoCloseable,Listener {
    record Span(String text,String font,int rgb){}
    record Person(String name,List<Span> spans,String texture,int ping,int weight){}
    record Roster(String title,int count,int max,List<Person> players,List<List<Span>> header,List<List<Span>> footer,int slots,String source){}
    record Result(long at,String json){}
    private final OrionBridge plugin;
    private final List<Path> roots=new CopyOnWriteArrayList<>();
    private final List<String> providers=new CopyOnWriteArrayList<>();
    private final Map<String,Plugin> hooked=new HashMap<>();
    private final ConcurrentMap<String,String> hookStates=new ConcurrentHashMap<>(),logStates=new ConcurrentHashMap<>();
    private long lastMissingWarning;
    private int tintPixels;
    String hookSummary(String name){return hookStates.getOrDefault(name,"Not loaded");}
    private void stateLog(String key,String value,boolean warning){if(closed||value.equals(logStates.put(key,value)))return;if(warning)plugin.getLogger().warning("[OrionRender] "+key+": "+value);else plugin.getLogger().info("[OrionRender] "+key+": "+value);}
    private Path oraxenSettings;
    private Plugin oraxenPlugin;
    private long lastOraxenRead;
    private volatile int registeredGlyphs;
    private volatile String oraxenState="NOT_DETECTED",tabSource="WAITING";
    private final TabView tabView=new TabView();
    private final String version;
    private final java.util.concurrent.ExecutorService vanillaWorker=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"OrionRender-VanillaFonts");t.setDaemon(true);return t;});
    private volatile String vanillaState="WAITING";
    private volatile int missingGlyphs;
    private final Map<Tint,BufferedImage> tints=new LinkedHashMap<>(128,.75f,true);
    private record Tint(RenderAssets.Glyph glyph,int rgb){}
    private volatile Path vanillaPack;
    private final java.util.concurrent.atomic.AtomicBoolean vanillaStarted=new java.util.concurrent.atomic.AtomicBoolean();
    TabView tabView(){return tabView;}
    private final ConcurrentMap<String,Map<String,byte[]>> generated=new ConcurrentHashMap<>();
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(1),r->{Thread t=new Thread(r,"OrionRender");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    private final java.util.concurrent.atomic.AtomicBoolean busy=new java.util.concurrent.atomic.AtomicBoolean();
    private volatile boolean closed,dirty=true;
    private volatile Result result;
    private volatile long lastScan;
    private RenderAssets assets=RenderAssets.empty();
    private final Map<String,BufferedImage> heads=new LinkedHashMap<>(128,.75f,true);
    private final Map<String,Long> skinFailures=new LinkedHashMap<>();
    private Map<String,Long> scanStamps=Map.of();
    private volatile String status="{\"state\":\"WAITING\",\"glyphs\":0}";
    OrionRender(OrionBridge plugin){
        this.plugin=plugin;version=plugin.getServer().getMinecraftVersion();
        roots.add(plugin.getDataFolder().toPath().resolve("render-packs"));
        hook("Oraxen","io.th0rgal.oraxen.api.events.OraxenPackGeneratedEvent",this::oraxen,"pack");
        hook("Nexo","com.nexomc.nexo.api.events.resourcepack.NexoPostPackGenerateEvent",this::nexo,"pack");
        hook("ItemsAdder","dev.lone.itemsadder.api.Events.ItemsAdderLoadDataEvent",e->{},"output_uncompressed");
        plugin.getServer().getPluginManager().registerEvents(this,plugin);
    }
    @org.bukkit.event.EventHandler
    public void providerEnabled(org.bukkit.event.server.PluginEnableEvent e){
        if(closed)return;String name=e.getPlugin().getName();
        if(name.equalsIgnoreCase("Oraxen"))hook("Oraxen","io.th0rgal.oraxen.api.events.OraxenPackGeneratedEvent",this::oraxen,"pack");
        else if(name.equalsIgnoreCase("Nexo"))hook("Nexo","com.nexomc.nexo.api.events.resourcepack.NexoPostPackGenerateEvent",this::nexo,"pack");
        else if(name.equalsIgnoreCase("ItemsAdder"))hook("ItemsAdder","dev.lone.itemsadder.api.Events.ItemsAdderLoadDataEvent",event->{},"output_uncompressed");
        else return;
        lastOraxenRead=0;dirty=true;result=null;
    }
    private void hook(String name,String event,java.util.function.Consumer<Event> handler,String folder){
        Plugin p=plugin.getServer().getPluginManager().getPlugin(name);if(p==null)for(Plugin candidate:plugin.getServer().getPluginManager().getPlugins())if(name.equalsIgnoreCase(candidate.getName())){p=candidate;break;}if(p==null||!p.isEnabled())return;
        if(!providers.contains(name))providers.add(name);Path root=p.getDataFolder().toPath().resolve(folder);if(!roots.contains(root))roots.add(root);if(name.equals("Oraxen")){oraxenSettings=p.getDataFolder().toPath().resolve("settings.yml");oraxenPlugin=p;oraxenState="DETECTED";}
        if(hooked.get(name)==p)return;hooked.put(name,p);hookStates.put(name,"Detected · local assets");
        try{
            Class<? extends Event> type=Class.forName(event,false,p.getClass().getClassLoader()).asSubclass(Event.class);
            plugin.getServer().getPluginManager().registerEvent(type,this,EventPriority.MONITOR,(listener,e)->{if(closed)return;try{handler.accept(e);}catch(RuntimeException|LinkageError problem){stateLog(name+" event","Asset capture failed ("+problem.getClass().getSimpleName()+")",true);}finally{dirty=true;result=null;}},plugin);
            hookStates.put(name,"Generation hook active"+(name.equals("Oraxen")?" · font API on demand":""));stateLog(name,"Generation hook active",false);
        }catch(ReflectiveOperationException|RuntimeException|LinkageError e){hookStates.put(name,"Event unavailable · local/API fallback");stateLog(name,"Generation event unavailable ("+e.getClass().getSimpleName()+"); local/API discovery remains active",true);}
    }
    private static Object call(Object obj,String name)throws ReflectiveOperationException{
        var m=obj.getClass().getMethod(name);if(!m.canAccess(obj)&&!m.trySetAccessible())throw new IllegalAccessException(name);return m.invoke(obj);
    }
    /** Only copy resettable in-memory streams; never consume a producer's live file stream. */
    private void oraxen(Event event){
        try{
            RenderAssets.Bytes files=new RenderAssets.Bytes();Object output=call(event,"getOutput");
            if(output instanceof Iterable<?> it){
                var byName=new LinkedHashMap<String,Object>();int seen=0;for(Object entry:it){if(++seen>24000)break;String name=String.valueOf(call(entry,"getPath"));if(RenderAssets.asset(name)&&byName.size()<8192)byName.put(name,entry);}
                for(var entry:byName.entrySet())if(entry.getKey().endsWith(".json")&&files.size<8*1024*1024)copyVirtual(files,entry.getKey(),entry.getValue());
                for(String name:files.referencedTextures()){if(files.size>=8*1024*1024)break;Object entry=byName.get(name);if(entry!=null)copyVirtual(files,name,entry);}
            }
            if(!files.data.isEmpty()){generated.put("Oraxen",Map.copyOf(files.data));stateLog("Oraxen assets","Captured "+files.data.size()+" font/texture files",false);}else stateLog("Oraxen assets","Generation event contained no readable font assets; trying FontManager and local files",true);
        }catch(ReflectiveOperationException|IOException|RuntimeException e){stateLog("Oraxen assets","Capture unavailable ("+e.getClass().getSimpleName()+")",true);}
    }
    private void copyVirtual(RenderAssets.Bytes files,String name,Object entry)throws ReflectiveOperationException,IOException{
        Object stream=call(entry,"getInputStream");if(!(stream instanceof InputStream in))return;
        if(in instanceof ByteArrayInputStream){synchronized(in){in.mark(RenderAssets.FILE_MAX+1);try{files.read(name,in);}finally{in.reset();}}return;}
        // VirtualFile also supports a fresh stream supplier. Only consume a stream
        // when the public API confirms independent instances; never consume a shared file stream.
        Object next=call(entry,"getInputStream");
        if(next instanceof InputStream second&&second!=in){try(in;second){files.read(name,in);}return;}
        if(in.markSupported()){synchronized(in){in.mark(RenderAssets.FILE_MAX+1);try{files.read(name,in);}finally{in.reset();}}}
    }
    /** Nexo exposes Creative's public resource pack object before obfuscation. Only referenced bitmap textures are copied. */
    private void nexo(Event event){
        try{
            Object pack=call(event,"getResourcePack");Object fonts=call(pack,"fonts"),textures=call(pack,"textures");
            if(fonts instanceof Map<?,?> m)fonts=m.values();if(textures instanceof Map<?,?> m)textures=m.values();
            if(!(fonts instanceof Iterable<?> fs)||!(textures instanceof Iterable<?> ts))return;
            RenderAssets.Bytes files=new RenderAssets.Bytes();Set<String> needed=new HashSet<>();int count=0;
            for(Object font:fs){if(++count>128)break;String key=String.valueOf(call(font,"key"));String[] parts=key.split(":",2);if(parts.length!=2)continue;JsonArray providers=new JsonArray();Object raw=call(font,"providers");
                if(raw instanceof Iterable<?> ps){int n=0;for(Object p:ps){if(++n>512)break;try{
                    JsonObject j=new JsonObject();
                    try{Object advance=call(p,"advances");if(advance instanceof Map<?,?> m){JsonObject values=new JsonObject();int limit=0;for(var value:m.entrySet()){if(++limit>8192)break;if(value.getValue() instanceof Number number)values.addProperty(String.valueOf(value.getKey()),number.intValue());}j.addProperty("type","space");j.add("advances",values);providers.add(j);continue;}}catch(ReflectiveOperationException ignored){}
                    try{Object ref=call(p,"id");if(ref!=null){j.addProperty("type","reference");j.addProperty("id",String.valueOf(ref));providers.add(j);continue;}}catch(ReflectiveOperationException ignored){}
                    String file=String.valueOf(call(p,"file"));Object chars=call(p,"characters");if(!(chars instanceof Iterable<?> rows))continue;
                    j.addProperty("type","bitmap");j.addProperty("file",file);j.addProperty("height",((Number)call(p,"height")).intValue());j.addProperty("ascent",((Number)call(p,"ascent")).intValue());JsonArray a=new JsonArray();for(Object row:rows){if(a.size()>=128)break;a.add(String.valueOf(row));}j.add("chars",a);providers.add(j);needed.add(RenderAssets.texture(file));
                }catch(ReflectiveOperationException|RuntimeException ignored){}}}
                JsonObject fontJson=new JsonObject();fontJson.add("providers",providers);files.put("assets/"+parts[0]+"/font/"+parts[1]+".json",fontJson.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            count=0;for(Object t:ts){if(++count>24000||files.size>=8*1024*1024)break;String name=RenderAssets.texture(String.valueOf(call(t,"key")));if(!needed.contains(name))continue;
                Object data=call(t,"data");var out=new ByteArrayOutputStream();OutputStream bounded=new OutputStream(){public void write(int v)throws IOException{if(out.size()>=RenderAssets.FILE_MAX)throw new IOException("asset limit");out.write(v);}public void write(byte[] b,int o,int n)throws IOException{if(n>RenderAssets.FILE_MAX-out.size())throw new IOException("asset limit");out.write(b,o,n);}};
                try{var method=data.getClass().getMethod("write",OutputStream.class);if(!method.canAccess(data)&&!method.trySetAccessible())continue;method.invoke(data,bounded);files.put(name,out.toByteArray());}catch(ReflectiveOperationException ignored){}
            }
            if(!files.data.isEmpty()){generated.put("Nexo",Map.copyOf(files.data));stateLog("Nexo assets","Captured "+files.data.size()+" font/texture files",false);}else stateLog("Nexo assets","No readable generated fonts",true);
        }catch(ReflectiveOperationException|RuntimeException e){stateLog("Nexo assets","Capture unavailable ("+e.getClass().getSimpleName()+")",true);}
    }
    /** Read already registered glyph metadata on the server thread, even if the generation event was missed. */
    private void captureOraxen(){
        if(oraxenPlugin==null||!oraxenPlugin.isEnabled())return;long now=System.currentTimeMillis();
        if(now-lastOraxenRead<30000&&!dirty)return;lastOraxenRead=now;
        try{
            Object manager=call(oraxenPlugin,"getFontManager");if(manager==null){oraxenState="WAITING_FOR_FONT_MANAGER";return;}
            Object raw=call(manager,"getGlyphs");if(raw instanceof Map<?,?> map)raw=map.values();if(!(raw instanceof Iterable<?> glyphs)){oraxenState="UNSUPPORTED_API";return;}
            Map<String,JsonArray> fonts=new LinkedHashMap<>();Map<String,Object[]> sheets=new LinkedHashMap<>();int n=0;
            for(Object glyph:glyphs){if(++n>4096)break;
                try{
                    Object key;try{key=call(glyph,"getTargetFont");}catch(ReflectiveOperationException e){try{key=call(glyph,"getFont");}catch(ReflectiveOperationException e2){key="minecraft:default";}}
                    String font=String.valueOf(key);if(!font.contains(":"))font="minecraft:"+font;
                    Object bitmap=null;try{bitmap=call(glyph,"getBitMap");}catch(ReflectiveOperationException ignored){}
                    if(bitmap!=null){sheets.putIfAbsent(font+"|"+String.valueOf(bitmap),new Object[]{font,key,bitmap});continue;}
                    Object json=call(glyph,"toJson");if(json==null)continue;
                    JsonObject j=JsonParser.parseString(json.toString()).getAsJsonObject();
                    if(j.has("file")&&j.has("chars"))fonts.computeIfAbsent(font,k->new JsonArray()).add(j);
                }catch(ReflectiveOperationException|RuntimeException ignored){}
            }
            for(Object[] sheet:sheets.values())try{
                Object bm=sheet[2],json=null;
                for(var method:bm.getClass().getMethods()){if(!method.getName().equals("toJson"))continue;Class<?>[] p=method.getParameterTypes();
                    if(p.length==2&&p[0].isInstance(manager)&&p[1].isInstance(sheet[1])){json=method.invoke(bm,manager,sheet[1]);break;}
                    if(p.length==1&&p[0].isInstance(manager)&&json==null)json=method.invoke(bm,manager);
                }
                if(json!=null)fonts.computeIfAbsent(String.valueOf(sheet[0]),k->new JsonArray()).add(JsonParser.parseString(json.toString()));
            }catch(ReflectiveOperationException|RuntimeException ignored){}
            RenderAssets.Bytes bytes=new RenderAssets.Bytes();
            for(var e:fonts.entrySet()){String[] key=e.getKey().split(":",2);JsonObject j=new JsonObject();j.add("providers",e.getValue());bytes.put("assets/"+key[0]+"/font/"+key[1]+".json",j.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));}
            registeredGlyphs=Math.min(n,4096);oraxenState=bytes.data.isEmpty()?"NO_FONT_DEFINITIONS":"FONT_API_CONNECTED";
            Map<String,byte[]> old=generated.put("OraxenAPI",Map.copyOf(bytes.data));if(old==null||!old.keySet().equals(bytes.data.keySet())||bytes.data.entrySet().stream().anyMatch(e->!Arrays.equals(e.getValue(),old.get(e.getKey()))))dirty=true;
        }catch(ReflectiveOperationException|RuntimeException|LinkageError e){oraxenState="FONT_API_UNAVAILABLE";}finally{stateLog("Oraxen font API",oraxenState+" · "+registeredGlyphs+" registered glyphs",!oraxenState.equals("FONT_API_CONNECTED"));}
    }
    private Path oraxenExport(){
        if(oraxenSettings==null||!Files.isRegularFile(oraxenSettings,LinkOption.NOFOLLOW_LINKS))return null;
        try{if(Files.size(oraxenSettings)>1024*1024)return null;
            var config=org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(oraxenSettings.toFile());String value=config.getString("pack.generation.unprotected-location",config.getString("Pack.generation.unprotected-location",""));
            if(value.isBlank())return null;Path path=Path.of(value).toAbsolutePath().normalize(),server=Path.of(".").toRealPath();if(Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&path.toRealPath().startsWith(server)&&path.getFileName().toString().endsWith(".zip"))return path;
        }catch(IOException|RuntimeException ignored){}return null;
    }
    private void startVanilla(){
        if(!vanillaStarted.compareAndSet(false,true)||closed)return;
        try{vanillaWorker.execute(()->{try{vanillaState="LOADING";vanillaPack=new VanillaFonts(plugin.getDataFolder().toPath().resolve("render-cache"),version).load();vanillaState="READY";dirty=true;result=null;stateLog("Vanilla fonts","Ready · Minecraft "+version,false);}catch(Exception|LinkageError e){vanillaState="UNAVAILABLE";stateLog("Vanilla fonts","Unavailable ("+e.getClass().getSimpleName()+"); using local/fallback fonts",true);}finally{vanillaWorker.shutdown();}});}catch(RejectedExecutionException ignored){}
    }
    private void refreshAssets(){
        startVanilla();long now=System.currentTimeMillis();if(!dirty&&now-lastScan<60000)return;
        boolean invalidated=dirty;dirty=false;lastScan=now;
        Map<String,Long> stamps=new HashMap<>();for(Path root:roots)try{if(Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS)){try(var paths=Files.walk(root,12)){var it=paths.iterator();int scanned=0;while(it.hasNext()&&scanned++<24000){Path p=it.next();if(Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)){String name=p.getFileName().toString();if(name.endsWith(".json")||name.endsWith(".png")||name.endsWith(".zip"))stamps.put(p.toString(),Files.getLastModifiedTime(p,LinkOption.NOFOLLOW_LINKS).toMillis()^Files.size(p));}}}}}catch(IOException|RuntimeException ignored){}
        Path official=oraxenExport();if(official!=null)try{stamps.put(official.toString(),Files.getLastModifiedTime(official,LinkOption.NOFOLLOW_LINKS).toMillis()^Files.size(official));}catch(IOException ignored){}
        if(!invalidated&&stamps.equals(scanStamps))return;scanStamps=Map.copyOf(stamps);
        RenderAssets.Bytes bytes=new RenderAssets.Bytes();int sources=0,errors=0;var directories=new ArrayList<Path>();var archives=new ArrayList<Path>();
        for(Path root:roots){try{if(!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))continue;directories.add(root);
            try(var stream=Files.list(root)){for(Path p:stream.sorted().limit(128).toList()){
                String n=p.getFileName().toString().toLowerCase(Locale.ROOT);
                if(Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS)&&(n.equals("generated")||n.equals("resourcepack")||n.equals("readable")||n.equals("uncompressed")||root.endsWith("render-packs")))directories.add(p);
                else if(n.endsWith(".zip")&&(root.endsWith("render-packs")||n.contains("readable")||n.contains("unobfuscated")||n.contains("unprotected")||n.contains("uncompressed")))archives.add(p);
            }}
        }catch(IOException|RuntimeException e){errors++;}}
        if(official!=null&&!archives.contains(official))archives.add(official);
        if(vanillaPack!=null)try{bytes.zip(vanillaPack,true,Set.of());sources++;}catch(IOException|RuntimeException e){errors++;}
        for(Path root:directories)try{bytes.directory(root,true,Set.of());sources++;}catch(IOException|RuntimeException e){errors++;}
        for(Path zip:archives)try{bytes.zip(zip,true,Set.of());sources++;}catch(IOException|RuntimeException e){errors++;}
        for(String provider:List.of("OraxenAPI","Oraxen","Nexo")){Map<String,byte[]> files=generated.get(provider);if(files!=null){files.forEach((name,data)->{if(name.endsWith(".json"))bytes.layer(name,data);});sources++;}}
        Set<String> needed=bytes.referencedTextures();
        if(vanillaPack!=null)try{bytes.zip(vanillaPack,false,needed);}catch(IOException|RuntimeException e){errors++;}
        for(Path root:directories)try{bytes.directory(root,false,needed);}catch(IOException|RuntimeException e){errors++;}
        for(Path zip:archives)try{bytes.zip(zip,false,needed);}catch(IOException|RuntimeException e){errors++;}
        for(String provider:List.of("OraxenAPI","Oraxen","Nexo")){Map<String,byte[]> files=generated.get(provider);if(files!=null)files.forEach((name,data)->{if(needed.contains(name))bytes.put(name,data);});}
        assets=RenderAssets.build(bytes.data);tints.clear();tintPixels=0;
        stateLog("Asset index",sources+" sources · "+assets.fonts+" fonts · "+assets.glyphs.size()+" glyphs · "+assets.skipped+" unsupported/skipped · "+errors+" read errors",errors>0);
        status="{\"state\":\"READY\",\"providers\":"+providers.size()+",\"sources\":"+sources+",\"glyphs\":"+assets.glyphs.size()+",\"fonts\":"+assets.fonts+",\"unsupported\":"+assets.skipped+",\"errors\":"+errors+"}";
    }
    String status(){return status.substring(0,status.length()-1)+",\"oraxen\":"+OrionBridge.quote(oraxenState)+",\"registeredGlyphs\":"+registeredGlyphs+",\"tabSource\":"+OrionBridge.quote(tabSource)+",\"vanillaFont\":"+OrionBridge.quote(vanillaState)+",\"missingGlyphs\":"+missingGlyphs+"}";}
    String request(String title){
        long now=System.currentTimeMillis();Result old=result;if(old!=null&&now-old.at()<5000&&!dirty)return old.json();
        if(closed)return "{\"state\":\"UNAVAILABLE\"}";
        if(busy.compareAndSet(false,true)){
            try{plugin.main(()->{if(closed){busy.set(false);return;}try{
                captureOraxen();Roster roster=plugin.renderRoster(title);tabSource=roster.source();stateLog("Tablist source",tabSource,tabSource.equals("ROSTER_FALLBACK"));
                worker.execute(()->{try{refreshAssets();String json=render(roster);if(!closed&&!dirty)result=new Result(System.currentTimeMillis(),json);}catch(Exception|LinkageError e){stateLog("Render","Failed ("+e.getClass().getSimpleName()+")",true);result=new Result(System.currentTimeMillis(),"{\"state\":\"ERROR\"}");}finally{busy.set(false);}});
            }catch(RuntimeException e){busy.set(false);}});}catch(RuntimeException e){busy.set(false);}
        }
        return "{\"state\":\"PENDING\"}";
    }
    static List<Span> spans(Component c){List<Span> out=new ArrayList<>();flatten(c,RenderAssets.DEFAULT,0xffffff,out,0,new int[]{0});return List.copyOf(out);}
    private static void flatten(Component c,String font,int rgb,List<Span> out,int depth,int[] length){
        if(depth>16||out.size()>=64||length[0]>=160)return;
        if(c.font()!=null)font=c.font().asString();if(c.color()!=null)rgb=c.color().value();
        if(c instanceof TextComponent t){String s=t.content().replaceAll("[\\p{Cntrl}&&[^\\n]]","");int max=Math.min(s.codePointCount(0,s.length()),160-length[0]);if(max>0){s=s.substring(0,s.offsetByCodePoints(0,max));legacySpans(s,font,rgb,out);length[0]+=max;}}
        for(Component child:c.children())flatten(child,font,rgb,out,depth+1,length);
    }
    private static final int[] LEGACY_COLORS={0x000000,0x0000aa,0x00aa00,0x00aaaa,0xaa0000,0xaa00aa,0xffaa00,0xaaaaaa,0x555555,0x5555ff,0x55ff55,0x55ffff,0xff5555,0xff55ff,0xffff55,0xffffff};
    /** Some TAB components contain literal legacy codes; consume them without losing the font key. */
    static void legacySpans(String s,String font,int rgb,List<Span> out){
        StringBuilder chunk=new StringBuilder();int current=rgb;
        for(int i=0;i<s.length()&&out.size()<64;i++){
            char ch=s.charAt(i);
            if(ch!='§'||i+1==s.length()){if(ch!='§')chunk.append(ch);continue;}
            char code=Character.toLowerCase(s.charAt(i+1));int digit=Character.digit(code,16);
            if(digit<0&&"klmnorx".indexOf(code)<0)continue;
            if(!chunk.isEmpty()){out.add(new Span(chunk.toString(),font,current));chunk.setLength(0);}
            i++;
            if(digit>=0)current=LEGACY_COLORS[digit];else if(code=='r')current=0xffffff;
            else if(code=='x'&&i+12<s.length()){
                int value=0;boolean valid=true;for(int j=1;j<=12;j+=2){int d=Character.digit(s.charAt(i+j+1),16);if(s.charAt(i+j)!='§'||d<0){valid=false;break;}value=value*16+d;}
                if(valid){current=value;i+=12;}
            }
        }
        if(!chunk.isEmpty()&&out.size()<64)out.add(new Span(chunk.toString(),font,current));
    }
    static List<List<Span>> lines(Component c){
        var out=new ArrayList<List<Span>>();var line=new ArrayList<Span>();for(Span s:spans(c)){String[] split=s.text().split("\n",-1);for(int i=0;i<split.length;i++){if(i>0){out.add(List.copyOf(line));line.clear();if(out.size()>=12)return List.copyOf(out);}if(!split[i].isEmpty())line.add(new Span(split[i],s.font(),s.rgb()));}}
        if(!line.isEmpty()||!out.isEmpty())out.add(List.copyOf(line));return List.copyOf(out);
    }
    private BufferedImage head(String id,long deadline){
        if(id==null||!id.matches("[a-fA-F0-9]{32,64}"))return null;BufferedImage cached=heads.get(id);if(cached!=null)return cached;
        if(System.nanoTime()>deadline||skinFailures.getOrDefault(id,0L)>System.currentTimeMillis())return null;
        try{URLConnection c=URI.create("https://textures.minecraft.net/texture/"+id).toURL().openConnection();c.setConnectTimeout(350);c.setReadTimeout(350);
            if(c instanceof HttpURLConnection h){h.setInstanceFollowRedirects(false);if(h.getResponseCode()!=200){h.disconnect();return null;}}
            byte[] bytes;try(InputStream in=c.getInputStream()){bytes=in.readNBytes(262145);}finally{if(c instanceof HttpURLConnection h)h.disconnect();}
            if(bytes.length>262144)return null;BufferedImage skin=RenderAssets.png(bytes,256);if(skin==null||skin.getWidth()!=64||skin.getHeight()<32)return null;
            BufferedImage face=new BufferedImage(8,8,BufferedImage.TYPE_INT_ARGB);Graphics2D g=face.createGraphics();g.drawImage(skin,0,0,8,8,8,8,16,16,null);g.drawImage(skin,0,0,8,8,40,8,48,16,null);g.dispose();
            heads.put(id,face);while(heads.size()>256)heads.remove(heads.keySet().iterator().next());return face;
        }catch(Exception e){skinFailures.put(id,System.currentTimeMillis()+60000);while(skinFailures.size()>256)skinFailures.remove(skinFailures.keySet().iterator().next());return null;}
    }
    private BufferedImage defaultHead;
    private long defaultRetry;
    private BufferedImage fallbackHead(long deadline){
        if(defaultHead==null&&System.currentTimeMillis()>=defaultRetry&&System.nanoTime()<deadline){
            defaultRetry=System.currentTimeMillis()+60000;
            try{var c=(HttpURLConnection)URI.create("https://mc-heads.net/avatar/MHF_Steve/8").toURL().openConnection();c.setConnectTimeout(350);c.setReadTimeout(350);c.setInstanceFollowRedirects(false);
                try{if(c.getResponseCode()==200)try(InputStream in=c.getInputStream()){var image=RenderAssets.png(in.readNBytes(65537),128);if(image!=null&&image.getWidth()==image.getHeight())defaultHead=image;}}finally{c.disconnect();}
            }catch(IOException|RuntimeException ignored){}
        }
        return defaultHead!=null?defaultHead:LOCAL_DEFAULT;
    }
    private static final BufferedImage LOCAL_DEFAULT=localDefault();
    private static BufferedImage localDefault(){
        // Deterministic offline fallback; no user-name lookups or claims about identity.
        String[] rows={"hhhhhhhh","hhhhhhhh","hhsssshh","ssssssss","swwsswws","swbssbws","sssmmsss","ssmmmmss"};
        var image=new BufferedImage(8,8,BufferedImage.TYPE_INT_ARGB);
        for(int y=0;y<8;y++)for(int x=0;x<8;x++)image.setRGB(x,y,0xff000000|switch(rows[y].charAt(x)){case 'h'->0x65432d;case 'w'->0xffffff;case 'b'->0x54568e;case 'm'->0x84533e;default->0xb78e6a;});
        return image;
    }
    private static final int ROW=18,SCALE=2;
    record Bounds(int left,int right,int top,int bottom){int width(){return right-left;}int height(){return bottom-top;}}
    static Bounds bounds(RenderAssets assets,FontMetrics fm,List<Span> spans){
        int pen=0,left=0,right=0,top=-14,bottom=4;
        for(Span s:spans)for(int cp:s.text().codePoints().toArray()){
            if(pen>=1500)break;var glyph=assets.glyph(s.font(),cp);
            if(glyph!=null){
                if(glyph.image()!=null){left=Math.min(left,pen);right=Math.max(right,pen+glyph.width()*SCALE+SCALE);top=Math.min(top,-glyph.ascent()*SCALE);bottom=Math.max(bottom,(glyph.height()-glyph.ascent())*SCALE+SCALE);}
                pen=Math.max(-1500,Math.min(1500,pen+glyph.advance()*SCALE));
            }else if(Character.getType(cp)!=Character.PRIVATE_USE&&!Character.isISOControl(cp)&&fm.getFont().canDisplay(cp)){
                left=Math.min(left,pen);pen+=fm.stringWidth(new String(Character.toChars(cp)));right=Math.max(right,pen+1);
            }
        }
        return new Bounds(left,Math.max(right,pen),top,bottom);
    }
    record Section(int top,int bottom,int width){int height(){return bottom-top;}}
    static Section sectionBounds(RenderAssets assets,FontMetrics fm,List<List<Span>> lines){
        if(lines.isEmpty())return new Section(0,0,0);int top=0,bottom=lines.size()*ROW,width=0;
        for(int i=0;i<lines.size();i++){var b=bounds(assets,fm,lines.get(i));int baseline=i*ROW+14;top=Math.min(top,baseline+b.top());bottom=Math.max(bottom,baseline+b.bottom());width=Math.max(width,b.width());}
        return new Section(top,bottom,width);
    }
    private int drawSection(Graphics2D g,List<List<Span>> lines,Section section,int y,int width){
        for(int i=0;i<lines.size();i++){var line=lines.get(i);var b=bounds(assets,g.getFontMetrics(),line);int x=(width-b.width())/2-b.left();text(g,line,x,y-section.top()+i*ROW+14,true,1500);}
        return y+section.height();
    }
    private RenderAssets.Glyph glyph(Span s,int cp){return assets.glyph(s.font(),cp);}
    private BufferedImage tinted(RenderAssets.Glyph glyph,int rgb){
        Tint key=new Tint(glyph,rgb);BufferedImage old=tints.get(key);if(old!=null)return old;
        int w=glyph.width()*SCALE,h=glyph.height()*SCALE;BufferedImage img=new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB);Graphics2D g=img.createGraphics();g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);g.drawImage(glyph.image(),0,0,w,h,null);g.dispose();
        int[] colors=img.getRGB(0,0,w,h,null,0,w);int rr=(rgb>>16)&255,gg=(rgb>>8)&255,bb=rgb&255;
        if(rgb!=0xffffff){for(int i=0;i<colors.length;i++){int c=colors[i];colors[i]=(c&0xff000000)|((((c>>16)&255)*rr/255)<<16)|((((c>>8)&255)*gg/255)<<8)|((c&255)*bb/255);}img.setRGB(0,0,w,h,colors,0,w);}
        int pixels=w*h;if(pixels<=524288){while(!tints.isEmpty()&&(tints.size()>=128||tintPixels+pixels>524288)){BufferedImage removed=tints.remove(tints.keySet().iterator().next());tintPixels-=removed.getWidth()*removed.getHeight();}tints.put(key,img);tintPixels+=pixels;}return img;
    }
    private int text(Graphics2D g,List<Span> spans,int x,int baseline,boolean draw,int max){
        int origin=x;
        for(Span s:spans)for(int cp:s.text().codePoints().toArray()){
            if(x-origin>=max)break;
            RenderAssets.Glyph glyph=glyph(s,cp);
            if(glyph!=null){
                if(draw&&glyph.image()!=null){int y=baseline-glyph.ascent()*SCALE;
                    g.drawImage(tinted(glyph,(s.rgb()&0xfcfcfc)>>2),x+SCALE,y+SCALE,null);g.drawImage(tinted(glyph,s.rgb()),x,y,null);}
                x=Math.max(origin-1500,Math.min(origin+1500,x+glyph.advance()*SCALE));continue;
            }
            // Private-use glyphs without a known provider are not printable text.
            if(Character.getType(cp)==Character.PRIVATE_USE||Character.isISOControl(cp))continue;
            String value=new String(Character.toChars(cp));if(!g.getFont().canDisplay(cp))continue;
            if(draw){g.setColor(new Color((s.rgb()&0xfcfcfc)>>2));g.drawString(value,x+1,baseline+1);g.setColor(new Color(s.rgb()));g.drawString(value,x,baseline);}
            x+=g.getFontMetrics().stringWidth(value);
        }
        return Math.min(max,Math.max(0,x-origin));
    }
    private String render(Roster roster)throws IOException{
        var missing=new HashSet<Integer>();var all=new ArrayList<List<Span>>();
        for(Person p:roster.players())all.add(p.spans());all.addAll(roster.header());all.addAll(roster.footer());
        for(var line:all)for(Span s:line)s.text().codePoints().filter(cp->Character.getType(cp)==Character.PRIVATE_USE&&assets.glyph(s.font(),cp)==null).forEach(missing::add);
        missingGlyphs=missing.size();long now=System.currentTimeMillis();if(missingGlyphs>0&&now-lastMissingWarning>=60000){lastMissingWarning=now;plugin.getLogger().warning("[OrionRender] "+missingGlyphs+" unresolved private-use glyphs across header, roster and footer; check local font assets.");}
        int n=Math.min(80,roster.players().size()),cols=Math.max(1,(n+19)/20),rows=Math.max(1,(n+cols-1)/cols);
        List<List<Span>> header=roster.header(),footer=roster.footer();
        if(!roster.source().startsWith("TAB")&&header.isEmpty())header=List.of(List.of(new Span(roster.title(),RenderAssets.DEFAULT,0xffffff)),List.of(new Span(roster.count()+" / "+roster.max()+" online",RenderAssets.DEFAULT,0xaaaaaa)));
        BufferedImage measure=new BufferedImage(1,1,BufferedImage.TYPE_INT_ARGB);Graphics2D mg=measure.createGraphics();Font font=new Font(Font.MONOSPACED,Font.PLAIN,16);mg.setFont(font);
        int cell=88,row=ROW,above=14,below=4;
        for(Person p:roster.players()){var b=bounds(assets,mg.getFontMetrics(),p.spans());cell=Math.max(cell,44+Math.min(330,b.width()));above=Math.max(above,Math.min(40,-b.top()));below=Math.max(below,Math.min(24,b.bottom()));}
        row=Math.max(ROW,above+below);cell=Math.min(cell,390);
        int body=cols*(cell+2)-2;var headBounds=sectionBounds(assets,mg.getFontMetrics(),header);var footBounds=sectionBounds(assets,mg.getFontMetrics(),footer);mg.dispose();
        int w=Math.min(1598,Math.max(body,Math.max(headBounds.width(),footBounds.width()))+8);
        int h=4+headBounds.height()+footBounds.height()+rows*row+(header.isEmpty()?0:2)+(footer.isEmpty()?0:2);
        if(h>2600||(long)w*h>4_200_000)return "{\"state\":\"ERROR\",\"reason\":\"layout limit\"}";
        BufferedImage image=new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB);Graphics2D g=image.createGraphics();g.setFont(font);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
        int y=2;g.setColor(new Color(128,128,128,40));g.fillRect(0,0,w,h);
        y=drawSection(g,header,headBounds,y,w);if(!header.isEmpty())y+=2;
        int left=Math.max(2,(w-body)/2);long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(1200);
        for(int i=0;i<n;i++){Person p=roster.players().get(i);int x=left+(i/rows)*(cell+2),yy=y+(i%rows)*row;
            g.setColor(new Color(150,150,150,58));g.fillRect(x,yy,cell,row-2);
            boolean real=!p.name().isEmpty();if(real){BufferedImage face=head(p.texture(),deadline);if(face==null)face=fallbackHead(deadline);g.drawImage(face,x,yy+(row-16)/2,16,16,null);}
            Shape clip=g.getClip();g.clipRect(x,yy,cell-22,row-2);var b=bounds(assets,g.getFontMetrics(),p.spans());text(g,p.spans(),x+(real?18:2)-b.left(),yy+above,true,cell-24);g.setClip(clip);
            if(p.ping()>=0){int bars=p.ping()<150?5:p.ping()<300?4:p.ping()<600?3:p.ping()<1000?2:1;for(int k=0;k<5;k++){g.setColor(k<bars?new Color(120,205,90):new Color(90,90,90));g.fillRect(x+cell-20+k*4,yy+(row-16)/2+14-(k+1)*2,3,(k+1)*2);}}
        }
        if(n==0){g.setColor(Color.WHITE);g.drawString("No players online",4,y+14);}y+=rows*row;if(!footer.isEmpty())y+=2;
        drawSection(g,footer,footBounds,y,w);
        g.dispose();
        if(h>1000||(long)w*h>1500000){double scale=Math.min(1000.0/h,Math.sqrt(1500000.0/((long)w*h)));var scaled=new BufferedImage(Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)),BufferedImage.TYPE_INT_ARGB);Graphics2D sg=scaled.createGraphics();sg.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);sg.drawImage(image,0,0,scaled.getWidth(),scaled.getHeight(),null);sg.dispose();image=scaled;}
        ByteArrayOutputStream out=new ByteArrayOutputStream();ImageIO.write(image,"PNG",out);if(out.size()>600000)return "{\"state\":\"ERROR\",\"reason\":\"image limit\"}";
        return "{\"state\":\"READY\",\"count\":"+roster.count()+",\"glyphs\":"+assets.glyphs.size()+",\"source\":"+OrionBridge.quote(roster.source())+",\"png\":\""+Base64.getEncoder().encodeToString(out.toByteArray())+"\"}";
    }
    @Override public void close(){closed=true;HandlerList.unregisterAll(this);worker.shutdownNow();vanillaWorker.shutdownNow();generated.clear();result=null;}
}
