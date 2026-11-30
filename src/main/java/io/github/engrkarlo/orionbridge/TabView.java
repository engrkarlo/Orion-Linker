package io.github.engrkarlo.orionbridge;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import java.lang.reflect.Method;
import java.util.*;

/** Read-only view of the live TAB state, not a second config/placeholder evaluator. */
final class TabView {
    record Entry(Player player,Component name,int order,String team){}
    record View(List<OrionRender.Person> rows,List<List<OrionRender.Span>> header,List<List<OrionRender.Span>> footer,int slots,String source){}
    private final Map<String,Method> methods=new HashMap<>();
    Object get(Object target,String name,Object... args)throws ReflectiveOperationException{
        if(target==null)return null;
        Class<?> type=target instanceof Class<?> c?c:target.getClass();String key=type.getName()+"#"+name+"/"+args.length;
        Method method=methods.get(key);
        if(method==null){outer:for(Method m:type.getMethods()){if(!m.getName().equals(name)||m.getParameterCount()!=args.length)continue;
            for(int i=0;i<args.length;i++){Class<?> p=m.getParameterTypes()[i];if(args[i]!=null&&!p.isInstance(args[i])&&!(p==int.class&&args[i] instanceof Integer))continue outer;}
            method=m;break;
        }if(method==null)throw new NoSuchMethodException(name);if(!method.canAccess(target instanceof Class<?>?null:target)&&!method.trySetAccessible())throw new IllegalAccessException(name);if(methods.size()<256)methods.put(key,method);}
        return method.invoke(target instanceof Class<?>?null:target,args);
    }
    Object optional(Object target,String name,Object... args){try{return get(target,name,args);}catch(ReflectiveOperationException|RuntimeException|LinkageError e){return null;}}
    private Object field(Object o,String field){try{return o==null?null:o.getClass().getField(field).get(o);}catch(ReflectiveOperationException|RuntimeException e){return null;}}
    private Component component(Object o){
        if(o instanceof Component c)return c;
        Object adventure=optional(o,"toAdventure");if(adventure instanceof Component c)return c;
        Object raw=optional(o,"getText");if(raw instanceof String s){
            Component c=Component.text(s);Object modifier=optional(o,"getModifier"),font=optional(modifier,"getFont"),color=optional(optional(modifier,"getColor"),"getRgb");
            if(font instanceof String k)try{c=c.font(net.kyori.adventure.key.Key.key(k));}catch(RuntimeException ignored){}
            if(color instanceof Number rgb)c=c.color(net.kyori.adventure.text.format.TextColor.color(rgb.intValue()));
            Object children=optional(o,"getExtra");if(children instanceof Iterable<?> list){int n=0;for(Object child:list){if(++n>64)break;c=c.append(component(child));}}return c;
        }
        Object legacy=optional(o,"toLegacyText");
        return legacy instanceof String s?LegacyComponentSerializer.legacySection().deserialize(s):Component.empty();
    }
    private Component format(Object formatter,Object tab,Player p){
        if(formatter==null||tab==null)return p.playerListName();
        StringBuilder value=new StringBuilder();for(String part:List.of("Prefix","Name","Suffix")){
            Object v=optional(formatter,"getOriginalReplaced"+part,tab);
            // The public API returns replaced values only for original config; custom
            // API overrides are read from tracked display names, not guessed here.
            if(v instanceof String s)value.append(s);else if(part.equals("Name"))value.append(p.getName());
        }
        return LegacyComponentSerializer.legacyAmpersand().deserialize(value.toString().replace('§','&'));
    }
    View read(Plugin provider,List<Player> visible,Map<UUID,OrionRender.Person> people){
        if(provider==null||!provider.isEnabled()||visible.isEmpty())return null;
        try{
            Class<?> cls=Class.forName("me.neznamy.tab.api.TabAPI",false,provider.getClass().getClassLoader());Object api=get(cls,"getInstance");
            // Use a regular publicly listed viewer. Never select vanished or hidden players.
            Player viewer=visible.stream().filter(p->!p.isOp()&&!p.hasPermission("orionbridge.admin")&&!p.hasPermission("tab.seevanished")).min(Comparator.comparing(Player::getName,String.CASE_INSENSITIVE_ORDER)).orElse(null);
            if(viewer==null)return null;
            Object tv=get(api,"getPlayer",viewer.getUniqueId()),list=get(tv,"getTabList");if(tv==null||list==null)return null;
            Object forced=optional(list,"getForcedDisplayNames");Map<?,?> names=forced instanceof Map<?,?> map?map:Map.of();
            Object entries=optional(list,"getEntries");Set<?> present=entries instanceof Collection<?> c?new HashSet<>(c):Set.of();
            var header=OrionRender.lines(component(optional(list,"getHeader")));
            var footer=OrionRender.lines(component(optional(list,"getFooter")));
            Object formatter=optional(api,"getTabListFormatManager"),sorting=optional(api,"getSortingManager");
            Object data=field(field(tv,"layoutData"),"currentLayout"),view=field(data,"view");
            if(view!=null){
                Object pattern=get(view,"getPattern"),manager=get(view,"getManager"),direction=get(get(manager,"getConfiguration"),"getDirection");
                int slots=Math.min(80,Math.max(0,((Number)get(pattern,"getSlotCount")).intValue()));if(slots==0)return null;
                Map<?,?> fixed=get(pattern,"getFixedSlots") instanceof Map<?,?> map?map:Map.of();
                var rows=new ArrayList<OrionRender.Person>(Collections.nCopies(slots,null));var translated=new TreeSet<Integer>();for(int slot=1;slot<=slots;slot++)translated.add(((Number)get(direction,"translateSlot",slot)).intValue());if(translated.size()!=slots)return null;var orderList=new ArrayList<>(translated);
                for(int slot=1;slot<=slots;slot++){
                    int order=((Number)get(direction,"translateSlot",slot)).intValue(); // TAB direction is 1-based
                    if(order<1||order>80)return null;
                    UUID id=(UUID)get(manager,"getUUID",slot);
                    Component text=fixed.containsKey(slot)&&names.containsKey(id)?component(names.get(id)):Component.empty();
                    rows.set(orderList.indexOf(order),new OrionRender.Person("",OrionRender.spans(text),"",-1,0));
                }
                for(Player p:visible){if(!viewer.canSee(p))continue;Object t=optional(api,"getPlayer",p.getUniqueId());if(t==null)continue;Object slot=optional(view,"getSlot",t);if(slot==null)continue;
                    Object id=optional(slot,"getUniqueId");if(id==null)continue;
                    int index=-1;for(int i=1;i<=slots;i++)if(id.equals(optional(manager,"getUUID",i))){index=orderList.indexOf(((Number)get(direction,"translateSlot",i)).intValue());break;}
                    if(index<0||index>=slots)continue;
                    var person=people.get(p.getUniqueId());if(person==null)continue;Component name=names.containsKey(id)?component(names.get(id)):format(formatter,t,p);
                    rows.set(index,new OrionRender.Person(person.name(),OrionRender.spans(name),person.texture(),person.ping(),person.weight()));
                }
                return new View(List.copyOf(rows),header,footer,slots,"TAB_LAYOUT");
            }
            var entriesOut=new ArrayList<Entry>();
            for(Player p:visible){if(!viewer.canSee(p))continue;Object t=optional(api,"getPlayer",p.getUniqueId());if(t==null)continue;
                Object id=optional(t,"getTablistId");if(id==null)id=p.getUniqueId();if(!present.isEmpty()&&!present.contains(id))continue;
                Component name=names.containsKey(id)?component(names.get(id)):format(formatter,t,p);
                Object forcedTeam=optional(sorting,"getForcedTeamName",t),team=forcedTeam==null?optional(sorting,"getOriginalTeamName",t):forcedTeam;
                entriesOut.add(new Entry(p,name,0,team==null?"":String.valueOf(team)));
            }
            entriesOut.sort(Comparator.comparing(Entry::team).thenComparing(e->e.player().getName(),String.CASE_INSENSITIVE_ORDER));
            var rows=new ArrayList<OrionRender.Person>();for(Entry e:entriesOut){var person=people.get(e.player().getUniqueId());if(person!=null)rows.add(new OrionRender.Person(person.name(),OrionRender.spans(e.name()),person.texture(),person.ping(),person.weight()));}
            return new View(List.copyOf(rows),header,footer,0,"TAB");
        }catch(ReflectiveOperationException|RuntimeException|LinkageError e){return null;}
    }
}
