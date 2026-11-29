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
    record Roster(String title,int count,int max,List<Person> players){}
    record Result(long at,String json){}
    private final OrionBridge plugin;
    private final List<Path> roots=new ArrayList<>();
    private final List<String> providers=new ArrayList<>();
    private Path oraxenSettings;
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
        this.plugin=plugin;
        roots.add(plugin.getDataFolder().toPath().resolve("render-packs"));
        hook("Oraxen","io.th0rgal.oraxen.api.events.OraxenPackGeneratedEvent",this::oraxen,"pack");
        hook("Nexo","com.nexomc.nexo.api.events.resourcepack.NexoPostPackGenerateEvent",this::nexo,"pack");
        hook("ItemsAdder","dev.lone.itemsadder.api.Events.ItemsAdderLoadDataEvent",e->{},"output_uncompressed");
    }
    private void hook(String name,String event,java.util.function.Consumer<Event> handler,String folder){
        Plugin p=plugin.getServer().getPluginManager().getPlugin(name);if(p==null||!p.isEnabled())return;
        providers.add(name);roots.add(p.getDataFolder().toPath().resolve(folder));if(name.equals("Oraxen"))oraxenSettings=p.getDataFolder().toPath().resolve("settings.yml");
        try{
            Class<? extends Event> type=Class.forName(event,false,p.getClass().getClassLoader()).asSubclass(Event.class);
            plugin.getServer().getPluginManager().registerEvent(type,this,EventPriority.MONITOR,(listener,e)->{if(closed)return;try{handler.accept(e);}catch(RuntimeException|LinkageError ignored){}finally{dirty=true;result=null;}},plugin);
        }catch(ReflectiveOperationException|RuntimeException|LinkageError ignored){}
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
            if(!files.data.isEmpty())generated.put("Oraxen",Map.copyOf(files.data));
        }catch(ReflectiveOperationException|IOException|RuntimeException ignored){}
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
            if(!files.data.isEmpty())generated.put("Nexo",Map.copyOf(files.data));
        }catch(ReflectiveOperationException|RuntimeException ignored){}
    }
    private Path oraxenExport(){
        if(oraxenSettings==null||!Files.isRegularFile(oraxenSettings,LinkOption.NOFOLLOW_LINKS))return null;
        try{if(Files.size(oraxenSettings)>1024*1024)return null;
            var config=org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(oraxenSettings.toFile());String value=config.getString("Pack.generation.unprotected-location","");
            if(value.isBlank())return null;Path path=Path.of(value).toAbsolutePath().normalize(),server=Path.of(".").toRealPath();if(Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&path.toRealPath().startsWith(server)&&path.getFileName().toString().endsWith(".zip"))return path;
        }catch(IOException|RuntimeException ignored){}return null;
    }
    private void refreshAssets(){
        long now=System.currentTimeMillis();if(!dirty&&now-lastScan<60000)return;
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
        for(Path root:directories)try{bytes.directory(root,true,Set.of());sources++;}catch(IOException|RuntimeException e){errors++;}
        for(Path zip:archives)try{bytes.zip(zip,true,Set.of());sources++;}catch(IOException|RuntimeException e){errors++;}
        for(String provider:List.of("Oraxen","Nexo")){Map<String,byte[]> files=generated.get(provider);if(files!=null){files.forEach((name,data)->{if(name.endsWith(".json"))bytes.put(name,data);});sources++;}}
        Set<String> needed=bytes.referencedTextures();
        for(Path root:directories)try{bytes.directory(root,false,needed);}catch(IOException|RuntimeException e){errors++;}
        for(Path zip:archives)try{bytes.zip(zip,false,needed);}catch(IOException|RuntimeException e){errors++;}
        for(String provider:List.of("Oraxen","Nexo")){Map<String,byte[]> files=generated.get(provider);if(files!=null)files.forEach((name,data)->{if(needed.contains(name))bytes.put(name,data);});}
        assets=RenderAssets.build(bytes.data);
        status="{\"state\":\"READY\",\"providers\":"+providers.size()+",\"sources\":"+sources+",\"glyphs\":"+assets.glyphs.size()+",\"fonts\":"+assets.fonts+",\"unsupported\":"+assets.skipped+",\"errors\":"+errors+"}";
    }
    String status(){return status;}
    String request(String title){
        long now=System.currentTimeMillis();Result old=result;if(old!=null&&now-old.at()<5000&&!dirty)return old.json();
        if(closed)return "{\"state\":\"UNAVAILABLE\"}";
        if(busy.compareAndSet(false,true)){
            try{plugin.main(()->{if(closed){busy.set(false);return;}try{
                Roster roster=plugin.renderRoster(title);
                worker.execute(()->{try{refreshAssets();String json=render(roster);if(!closed&&!dirty)result=new Result(System.currentTimeMillis(),json);}catch(Exception|LinkageError e){result=new Result(System.currentTimeMillis(),"{\"state\":\"ERROR\"}");}finally{busy.set(false);}});
            }catch(RuntimeException e){busy.set(false);}});}catch(RuntimeException e){busy.set(false);}
        }
        return "{\"state\":\"PENDING\"}";
    }
    static List<Span> spans(Component c){List<Span> out=new ArrayList<>();flatten(c,RenderAssets.DEFAULT,0xffffff,out,0,new int[]{0});return List.copyOf(out);}
    private static void flatten(Component c,String font,int rgb,List<Span> out,int depth,int[] length){
        if(depth>16||out.size()>=64||length[0]>=160)return;
        if(c.font()!=null)font=c.font().asString();if(c.color()!=null)rgb=c.color().value();
        if(c instanceof TextComponent t){String s=t.content().replaceAll("[\\p{Cntrl}]","");int max=Math.min(s.codePointCount(0,s.length()),160-length[0]);if(max>0){s=s.substring(0,s.offsetByCodePoints(0,max));out.add(new Span(s,font,rgb));length[0]+=max;}}
        for(Component child:c.children())flatten(child,font,rgb,out,depth+1,length);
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
    private String render(Roster roster)throws IOException{
        int n=Math.min(80,roster.players().size()),cols=Math.max(1,(n+19)/20),rows=Math.max(1,(n+cols-1)/cols),cell=300,w=cols*cell+12,h=56+rows*38;
        BufferedImage image=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);Graphics2D g=image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
        g.setColor(new Color(22,22,26));g.fillRect(0,0,w,h);g.setFont(new Font(Font.MONOSPACED,Font.BOLD,18));g.setColor(new Color(217,167,255));String title=roster.title();if(title.length()>48)title=title.substring(0,48);g.drawString(title,Math.max(8,(w-g.getFontMetrics().stringWidth(title))/2),21);
        g.setFont(new Font(Font.MONOSPACED,Font.PLAIN,12));String online=roster.count()+" / "+roster.max()+" online"+(roster.count()>n?" · first "+n:"");g.setColor(new Color(155,235,155));g.drawString(online,Math.max(8,(w-g.getFontMetrics().stringWidth(online))/2),39);
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(1200);
        for(int i=0;i<n;i++){Person p=roster.players().get(i);int x=6+(i/rows)*cell,y=48+(i%rows)*38;g.setColor(new Color(49,49,54));g.fillRect(x,y,cell-4,34);
            BufferedImage face=head(p.texture(),deadline);if(face!=null)g.drawImage(face,x+4,y+5,24,24,null);else{g.setColor(new Color(100,100,110));g.fillRect(x+4,y+5,24,24);g.setColor(Color.WHITE);g.drawString("?",x+12,y+21);}
            Shape clip=g.getClip();g.clipRect(x+31,y,cell-77,34);int px=x+34,base=y+25;
            List<Span> spans=p.spans().isEmpty()?List.of(new Span(p.name(),RenderAssets.DEFAULT,0xffffff)):p.spans();
            for(Span span:spans){g.setColor(new Color(span.rgb()));for(int cp:span.text().codePoints().toArray()){if(px>x+cell-48)break;RenderAssets.Glyph glyph=assets.glyph(span.font(),cp);if(glyph!=null){if(glyph.image()!=null)g.drawImage(glyph.image(),px,base-glyph.ascent()*2,glyph.width()*2,glyph.height()*2,null);px+=glyph.advance()*2;}else if(!Character.isISOControl(cp)){String s=new String(Character.toChars(cp));g.drawString(s,px,base);px+=g.getFontMetrics().stringWidth(s);}}}
            g.setClip(clip);int bars=p.ping()<150?5:p.ping()<300?4:p.ping()<600?3:p.ping()<1000?2:1;for(int k=0;k<5;k++){g.setColor(k<bars?new Color(100,210,110):new Color(85,85,85));g.fillRect(x+cell-34+k*5,y+27-(k+1)*4,3,(k+1)*4);}
        }
        if(n==0){g.setColor(Color.LIGHT_GRAY);g.drawString("No players online",12,75);}
        g.dispose();ByteArrayOutputStream out=new ByteArrayOutputStream();ImageIO.write(image,"PNG",out);if(out.size()>600000)return "{\"state\":\"ERROR\",\"reason\":\"image limit\"}";
        return "{\"state\":\"READY\",\"count\":"+roster.count()+",\"glyphs\":"+assets.glyphs.size()+",\"png\":\""+Base64.getEncoder().encodeToString(out.toByteArray())+"\"}";
    }
    @Override public void close(){closed=true;HandlerList.unregisterAll(this);worker.shutdownNow();generated.clear();result=null;}
}
