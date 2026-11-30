package io.github.engrkarlo.orionbridge;

import com.google.gson.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** Selective, bounded image assets. Never extracts a resource pack to disk. */
final class RenderAssets {
    static final int FILE_MAX=2*1024*1024, TOTAL_MAX=24*1024*1024, ENTRY_MAX=4096;
    static final String DEFAULT="minecraft:default";
    record Glyph(BufferedImage image,int width,int height,int ascent,int advance){}
    record GlyphKey(String font,int cp){}
    static boolean asset(String p){return p!=null&&p.length()<240&&!p.contains("..")&&p.matches("assets/[a-z0-9_.-]+/(font/[a-z0-9_./-]+\\.json|textures/[a-z0-9_./-]+\\.png)");}
    static String texture(String key){String[] p=key.split(":",2);return "assets/"+(p.length==2?p[0]:"minecraft")+"/textures/"+p[p.length-1];}
    static final class Bytes {
        final Map<String,byte[]> data=new LinkedHashMap<>();int size;
        void put(String name,byte[] value){
            if(!asset(name)||value==null||value.length==0||value.length>FILE_MAX||data.size()>=ENTRY_MAX&&!data.containsKey(name))return;
            byte[] old=data.get(name);int next=size-(old==null?0:old.length)+value.length;if(next>TOTAL_MAX)return;
            data.put(name,value);size=next;
        }
        void merge(Map<String,byte[]> files){files.forEach(this::put);}
        void layer(String name,byte[] value){
            byte[] lower=data.get(name);if(lower!=null&&name.endsWith(".json")&&!Arrays.equals(lower,value))try{
                JsonObject upper=JsonParser.parseString(new String(value,java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();JsonArray high=upper.getAsJsonArray("providers"),low=JsonParser.parseString(new String(lower,java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("providers");
                if(high!=null&&low!=null){int limit=512;for(JsonElement p:low){if(high.size()>=limit)break;high.add(p);}value=upper.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);}
            }catch(RuntimeException ignored){}put(name,value);
        }
        void read(String name,InputStream input)throws IOException{if(asset(name)&&size<TOTAL_MAX){byte[] data=input.readNBytes(FILE_MAX+1);if(data.length<=FILE_MAX)layer(name,data);}}
        Set<String> referencedTextures(){
            Set<String> needed=new HashSet<>();
            for(var e:data.entrySet()){if(!e.getKey().endsWith(".json"))continue;try{
                JsonArray providers=JsonParser.parseString(new String(e.getValue(),java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("providers");
                if(providers==null)continue;for(JsonElement provider:providers){if(needed.size()>=ENTRY_MAX)break;JsonObject p=provider.getAsJsonObject();if(p.has("type")&&p.get("type").getAsString().replace("minecraft:","").equals("bitmap")&&p.has("file")){String name=texture(p.get("file").getAsString());if(asset(name))needed.add(name);}}
            }catch(RuntimeException ignored){}}
            return needed;
        }
        void directory(Path root,boolean fonts,Set<String> needed)throws IOException{
            if(!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(root))return;
            Path real=root.toRealPath();Path assets=root.resolve("assets");
            if(!fonts){for(String name:needed){if(size>=TOTAL_MAX||Thread.currentThread().isInterrupted())break;Path file=root.resolve(name);if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)&&name.startsWith("assets/minecraft/"))file=root.resolve(name.substring("assets/minecraft/".length()));
                if(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)&&file.toRealPath().startsWith(real)&&Files.size(file)<=FILE_MAX)try(InputStream in=Files.newInputStream(file)){read(name,in);}
            }return;}
            var folders=new ArrayList<Path>();if(Files.isDirectory(assets,LinkOption.NOFOLLOW_LINKS))try(var paths=Files.list(assets)){for(Path ns:paths.sorted().limit(128).toList())if(!Files.isSymbolicLink(ns))folders.add(ns.resolve("font"));}
            folders.add(root.resolve("font"));
            for(Path folder:folders){if(!Files.isDirectory(folder,LinkOption.NOFOLLOW_LINKS))continue;try(var paths=Files.walk(folder,8)){
                var iter=paths.iterator();int seen=0;while(iter.hasNext()&&seen++<2048&&size<TOTAL_MAX&&!Thread.currentThread().isInterrupted()){
                    Path p=iter.next();String name=root.relativize(p).toString().replace('\\','/');if(name.startsWith("font/"))name="assets/minecraft/"+name;
                    if(!name.endsWith(".json")||!asset(name)||!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)||!p.toRealPath().startsWith(real)||Files.size(p)>FILE_MAX)continue;
                    try(InputStream in=Files.newInputStream(p)){read(name,in);}
                }
            }}
        }
        void zip(Path zip,boolean fonts,Set<String> needed)throws IOException{
            if(!Files.isRegularFile(zip,LinkOption.NOFOLLOW_LINKS)||Files.size(zip)>256L*1024*1024)return;
            try(ZipFile z=new ZipFile(zip.toFile())){
                if(!fonts){for(String name:needed){if(size>=TOTAL_MAX||Thread.currentThread().isInterrupted())break;ZipEntry e=z.getEntry(name);if(valid(e))try(InputStream in=z.getInputStream(e)){read(name,in);}}return;}
                var entries=z.entries();int seen=0;
                while(entries.hasMoreElements()&&seen++<24000&&size<TOTAL_MAX&&!Thread.currentThread().isInterrupted()){
                    ZipEntry e=entries.nextElement();if(!e.getName().endsWith(".json")||!e.getName().contains("/font/")||!valid(e))continue;
                    try(InputStream in=z.getInputStream(e)){read(e.getName(),in);}
                }
            }
        }
        private boolean valid(ZipEntry e){return e!=null&&!e.isDirectory()&&asset(e.getName())&&e.getSize()>=0&&e.getSize()<=FILE_MAX&&e.getCompressedSize()>0&&e.getSize()<=e.getCompressedSize()*200L;}

    }
    static BufferedImage png(byte[] bytes,int max)throws IOException{
        if(bytes==null||bytes.length>FILE_MAX||bytes.length<8||bytes[0]!=(byte)137||bytes[1]!=80||bytes[2]!=78||bytes[3]!=71)return null;
        try(var input=new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))){
            Iterator<ImageReader> readers=ImageIO.getImageReadersByFormatName("png");if(!readers.hasNext())return null;ImageReader r=readers.next();
            try{r.setInput(input,true,true);int w=r.getWidth(0),h=r.getHeight(0);if(w<1||h<1||w>max||h>max||(long)w*h>1_048_576)return null;return r.read(0);}finally{r.dispose();}
        }
    }
    final Map<GlyphKey,Glyph> glyphs;final Map<Integer,Glyph> uniquePrivate;final int fonts;final int skipped;
    private RenderAssets(Map<GlyphKey,Glyph> glyphs,int fonts,int skipped){this.glyphs=Map.copyOf(glyphs);this.fonts=fonts;this.skipped=skipped;Map<Integer,Glyph> unique=new HashMap<>();Set<Integer> ambiguous=new HashSet<>();for(var e:glyphs.entrySet()){int cp=e.getKey().cp();if(Character.getType(cp)!=Character.PRIVATE_USE)continue;Glyph old=unique.putIfAbsent(cp,e.getValue());if(old!=null&&!old.equals(e.getValue()))ambiguous.add(cp);}ambiguous.forEach(unique::remove);uniquePrivate=Map.copyOf(unique);}
    static RenderAssets empty(){return new RenderAssets(Map.of(),0,0);}
    static RenderAssets build(Map<String,byte[]> bytes){
        Map<GlyphKey,Glyph> result=new HashMap<>();Map<String,BufferedImage> images=new HashMap<>();Map<String,List<String>> references=new HashMap<>();int fonts=0,skipped=0,pixels=0;
        for(var entry:bytes.entrySet()){
            String path=entry.getKey();if(!path.endsWith(".json")||!path.contains("/font/"))continue;
            if(fonts++>=128)break;
            String[] parts=path.split("/",4);String key=parts[1]+":"+parts[3].substring(0,parts[3].length()-5);
            try{
                JsonArray providers=JsonParser.parseString(new String(entry.getValue(),java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("providers");
                if(providers==null)continue;int count=0;
                for(JsonElement provider:providers){
                    if(++count>512||result.size()>=8192||Thread.currentThread().isInterrupted())break;
                    try{
                        JsonObject p=provider.getAsJsonObject();String type=p.get("type").getAsString().replace("minecraft:","");
                        if(type.equals("space")){
                            for(var e:p.getAsJsonObject("advances").entrySet()){if(result.size()>=8192)break;int[] c=e.getKey().codePoints().toArray();if(c.length==1)result.putIfAbsent(new GlyphKey(key,c[0]),new Glyph(null,0,0,0,Math.max(-1024,Math.min(1024,e.getValue().getAsInt()))));}
                            continue;
                        }
                        if(type.equals("reference")){String ref=p.get("id").getAsString();var refs=references.computeIfAbsent(key,k->new ArrayList<>());if(refs.size()<16)refs.add(ref.contains(":")?ref:"minecraft:"+ref);continue;}
                        if(!type.equals("bitmap")){skipped++;continue;}
                        String file=texture(p.get("file").getAsString());BufferedImage image=images.get(file);
                        if(image==null){image=png(bytes.get(file),1024);if(image==null||pixels+(long)image.getWidth()*image.getHeight()>4_194_304){skipped++;continue;}pixels+=image.getWidth()*image.getHeight();images.put(file,image);}
                        int h=p.has("height")?p.get("height").getAsInt():8,ascent=p.has("ascent")?p.get("ascent").getAsInt():7;
                        JsonArray rows=p.getAsJsonArray("chars");if(rows==null||rows.isEmpty()||h<1||h>256||ascent<-256||ascent>256){skipped++;continue;}
                        int cols=rows.get(0).getAsString().codePointCount(0,rows.get(0).getAsString().length());
                        if(cols<1||rows.size()>128||(long)cols*rows.size()>8192||image.getWidth()%cols!=0||image.getHeight()%rows.size()!=0)continue;
                        int w=image.getWidth()/cols,ch=image.getHeight()/rows.size();
                        for(int y=0;y<rows.size();y++){int[] cps=rows.get(y).getAsString().codePoints().toArray();if(cps.length!=cols)continue;
                            for(int x=0;x<cols&&result.size()<8192;x++){if(cps[x]==0)continue;GlyphKey gk=new GlyphKey(key,cps[x]);if(result.containsKey(gk))continue;
                                BufferedImage cell=image.getSubimage(x*w,y*ch,w,ch);int edge=w-1;while(edge>=0){boolean ink=false;for(int yy=0;yy<ch;yy++)if((cell.getRGB(edge,yy)>>>24)!=0){ink=true;break;}if(ink)break;edge--;}
                                int advance=Math.max(1,Math.round((edge+1)*(float)h/ch)+1),width=Math.max(1,Math.round(w*(float)h/ch));
                                if(width<=768&&(long)width*h<=196608)result.put(gk,new Glyph(cell,width,h,ascent,advance));else skipped++;
                            }
                        }
                    }catch(RuntimeException|IOException ignored){skipped++;}
                }
            }catch(RuntimeException ignored){skipped++;}
        }
        for(int round=0;round<8&&result.size()<8192;round++){
            int before=result.size(),budget=65536;Map<String,List<Map.Entry<GlyphKey,Glyph>>> byFont=new HashMap<>();
            for(var g:new ArrayList<>(result.entrySet()))byFont.computeIfAbsent(g.getKey().font(),k->new ArrayList<>()).add(g);
            outer:for(var entry:references.entrySet())for(String ref:entry.getValue())for(var g:byFont.getOrDefault(ref,List.of())){
                if(result.size()>=8192||--budget<=0)break outer;result.putIfAbsent(new GlyphKey(entry.getKey(),g.getKey().cp()),g.getValue());
            }
            if(result.size()==before)break;
        }
        return new RenderAssets(result,fonts,skipped);
    }
    Glyph glyph(String font,int cp){Glyph g=glyphs.get(new GlyphKey(font,cp));if(g==null&&!font.equals(DEFAULT))g=glyphs.get(new GlyphKey(DEFAULT,cp));return g==null?uniquePrivate.get(cp):g;}
}
