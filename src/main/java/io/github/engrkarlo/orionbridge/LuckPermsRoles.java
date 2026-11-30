package io.github.engrkarlo.orionbridge;

import net.luckperms.api.*;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.Node;
import net.luckperms.api.node.types.InheritanceNode;
import org.bukkit.entity.Player;
import org.bukkit.configuration.file.YamlConfiguration;
import java.util.*;
import java.time.Instant;

/** Only explicitly allowed, temporary, transient inheritance nodes are managed.
 * Manual persistent and pre-existing transient memberships are untouched. */
final class LuckPermsRoles implements AutoCloseable {
    private final LuckPerms api=LuckPermsProvider.get();
    private final OrionBridge plugin;
    private final Set<String> groups,permissions,privilegedGroups,privilegedPermissions;
    private final Set<UUID> dirty=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.atomic.AtomicBoolean allDirty=new java.util.concurrent.atomic.AtomicBoolean();
    private final net.luckperms.api.event.EventSubscription<net.luckperms.api.event.user.UserDataRecalculateEvent> rankSubscription;
    private final net.luckperms.api.event.EventSubscription<net.luckperms.api.event.node.NodeMutateEvent> groupSubscription;
    private final org.bukkit.scheduler.BukkitTask rankTask;
    private final Map<UUID,Map<String,String>> authorizedTokens=new HashMap<>();
    private volatile String privilegedJson="{}";
    private long nextGraphRefresh;
    private final boolean offlineReconciliation,observedOffline,discordManaged;
    private volatile String managedJson="{}";
    private final String authmeRealm;
    private final java.util.concurrent.Semaphore rankSlots=new java.util.concurrent.Semaphore(4),providerSlots=new java.util.concurrent.Semaphore(4);
    private final Map<UUID,Map<String,InheritanceNode>> owned=new HashMap<>();
    LuckPermsRoles(OrionBridge plugin,YamlConfiguration cfg){
        this.plugin=plugin;
        discordManaged=cfg.getBoolean("roles.discord-managed",true);
        offlineReconciliation=cfg.getBoolean("roles.offline-reconciliation",true);
        observedOffline=cfg.getBoolean("roles.offline-observed-identities",false);
        authmeRealm=cfg.getString("verification.authme-realm","");
        groups=Set.copyOf(cfg.getStringList("roles.allowed-groups"));
        permissions=Set.copyOf(cfg.getStringList("roles.allowed-permissions"));
        privilegedGroups=Set.copyOf(cfg.getStringList("roles.privileged-groups"));
        privilegedPermissions=Set.copyOf(cfg.getStringList("roles.privileged-permissions"));
        rankSubscription=api.getEventBus().subscribe(plugin,net.luckperms.api.event.user.UserDataRecalculateEvent.class,event->{if(dirty.size()<4096)dirty.add(event.getUser().getUniqueId());else allDirty.set(true);});
        groupSubscription=api.getEventBus().subscribe(plugin,net.luckperms.api.event.node.NodeMutateEvent.class,event->{if(event.getTarget() instanceof Group)allDirty.set(true);});
        refreshPrivilegedJson();
        rankTask=plugin.getServer().getScheduler().runTaskTimer(plugin,this::flushRankEvents,2L,2L);
    }
    /** Event handlers only queue identities. All Bukkit calls and owned mutations remain on the main thread. */
    private void flushRankEvents(){
        var gate=plugin.verification();if(gate==null)return;
        boolean all=allDirty.getAndSet(false);
        long now=System.currentTimeMillis();if(all||now>=nextGraphRefresh){String before=privilegedJson,managedBefore=managedJson;refreshPrivilegedJson();nextGraphRefresh=now+5000;if(!before.equals(privilegedJson)||!managedBefore.equals(managedJson)){all=true;gate.invalidateRankPolicy();}}
        if(all)gate.invalidateRankPolicy();
        int budget=128;
        if(all)for(Player p:plugin.getServer().getOnlinePlayers())dirty.add(p.getUniqueId());
        for(UUID id:List.copyOf(dirty)){
            if(budget--<=0)break;if(!dirty.remove(id))continue;
            Player p=plugin.getServer().getPlayer(id);if(p==null||!p.isOnline())continue;
            var tokens=authorizedTokens.get(id);
            if(tokens!=null){var nodes=owned.get(id);if(nodes!=null){
                User user=api.getUserManager().getUser(id);
                if(user!=null)for(var it=nodes.entrySet().iterator();it.hasNext();){var e=it.next();String token=tokens.get(e.getKey());
                    if(token==null||!allowedToken(token)){user.transientData().remove(e.getValue());it.remove();}
                }
                if(nodes.isEmpty()){owned.remove(id);authorizedTokens.remove(id);}
            }}
            gate.rankChanged(id);
        }
    }
    /** Local config grants permission to propose a group; its exact graph digest is
     * also bound to the Discord approval and to every signed lease. */
    String privilegedDigest(String name){return graphDigest(name,false);}
    private String graphDigest(String name,boolean remote){
        if(remote?!discordManaged:!privilegedGroups.contains(name)||!groups.contains(name))return null;
        if(!name.matches("[a-z0-9_-]{1,40}"))return null;
        var rows=new TreeSet<String>();
        if(!privilegedGraph(name,new HashSet<>(),rows,0,remote))return null;
        try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(String.join("\n",rows).getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
        catch(java.security.GeneralSecurityException e){throw new IllegalStateException(e);}
    }
    private boolean privilegedGraph(String name,Set<String> seen,Set<String> rows,int depth,boolean remote){
        if(depth>12||!remote&&!groups.contains(name)||!seen.add(name)||rows.size()>2000)return false;
        Group group=api.getGroupManager().getGroup(name);if(group==null)return false;
        try{
            for(Node node:group.getNodes()){
                if(node.hasExpired())continue;
                // Privileged grants are intentionally limited to stable, global graph nodes.
                if(!node.getContexts().isEmpty()||node.getExpiry()!=null)return false;
                String key=node.getKey().toLowerCase(Locale.ROOT);
                rows.add(name+"|"+key+"|"+node.getValue());
                if(!node.getValue())continue;
                if(node instanceof InheritanceNode i){if(!privilegedGraph(i.getGroupName(),seen,rows,depth+1,remote))return false;continue;}
                if(key.startsWith("prefix.")||key.startsWith("suffix.")||key.startsWith("meta.")||key.startsWith("weight."))continue;
                // Never delegate permission administration, OP, arbitrary command execution or bridge control.
                if(key.contains("*")||key.startsWith("luckperms.")||key.startsWith("orionbridge.")||key.startsWith("bukkit.command.op")||key.startsWith("minecraft.command.op")||key.startsWith("minecraft.command.execute")||key.startsWith("minecraft.command.function")||key.startsWith("minecraft.command.schedule")||key.startsWith("bukkit.command.reload")||key.startsWith("minecraft.command.reload")||key.startsWith("minecraft.command.stop")||key.startsWith("bukkit.command.stop")||key.startsWith("minecraft.command.datapack")||key.startsWith("minecraft.command.debug")||key.startsWith("minecraft.command.transfer")||key.startsWith("minecraft.command.deop")||key.startsWith("bukkit.command.deop")||key.startsWith("essentials.sudo")||key.startsWith("essentials.op")||key.startsWith("essentials.eco")||!remote&&!(privilegedPermissions.contains(key)||permissions.contains(key)))return false;
            }
            return true;
        }finally{seen.remove(name);}
    }
    String privilegedGroupsJson(){return privilegedJson;}
    private void refreshPrivilegedJson(){
        var rows=new ArrayList<String>();
        privilegedGroups.stream().sorted().limit(20).forEach(name->{String digest=privilegedDigest(name);if(digest!=null)rows.add(OrionBridge.quote(name)+":"+OrionBridge.quote(digest));});
        privilegedJson="{"+String.join(",",rows)+"}";
        var managed=new ArrayList<String>();
        if(discordManaged)api.getGroupManager().getLoadedGroups().stream().map(Group::getName).filter(n->n.matches("[a-z0-9_-]{1,40}")).sorted().limit(100).forEach(name->{String digest=graphDigest(name,true);if(digest!=null)managed.add(OrionBridge.quote(name)+":"+OrionBridge.quote(digest));});
        managedJson="{"+String.join(",",managed)+"}";
    }
    boolean discordManaged(){return discordManaged;}
    String managedGroupsJson(){return managedJson;}
    static boolean validToken(String token){return token.matches("[a-z0-9_-]{1,40}|![a-z0-9_-]{1,40}:[a-f0-9]{64}");}
    private static String groupName(String token){return token.startsWith("!")?token.substring(1,token.indexOf(':')):token;}
    private boolean allowedToken(String token){
        if(!validToken(token))return false;
        String name=groupName(token);
        if(token.startsWith("!")){String digest=graphDigest(name,true);if(digest!=null&&token.equals("!"+name+":"+digest))return true;digest=privilegedDigest(name);return digest!=null&&token.equals("!"+name+":"+digest);}
        return !privilegedGroups.contains(name)&&safe(name,new HashSet<>(),0);
    }
    String availableGroups(){
        return "["+api.getGroupManager().getLoadedGroups().stream().map(Group::getName)
            .filter(n->n.matches("[a-z0-9_-]{1,40}")).sorted().limit(100).map(OrionBridge::quote).collect(java.util.stream.Collectors.joining(","))+"]";
    }
    String primary(UUID uuid){
        User user=api.getUserManager().getUser(uuid);
        return user==null?"":user.getPrimaryGroup();
    }
    /** Observe only persistent, positive, non-expired global direct memberships.
     * Bridge-owned transient grants cannot feed back into Discord output roles. */
    String directGroups(UUID uuid){
        User user=api.getUserManager().getUser(uuid);return user==null?null:directGroups(user);
    }
    private String directGroups(User user){
        var nodes=user.data().toCollection();
        Set<String> denied=new HashSet<>();
        for(var n:nodes)if(n instanceof InheritanceNode i&&!n.getValue()&&!n.hasExpired()&&n.getContexts().isEmpty())denied.add(i.getGroupName());
        var names=nodes.stream()
            .filter(n->n instanceof InheritanceNode i&&n.getValue()&&!n.hasExpired()&&n.getContexts().isEmpty()&&!denied.contains(i.getGroupName()))
            .map(n->((InheritanceNode)n).getGroupName()).filter(n->n.matches("[a-z0-9_-]{1,40}")).distinct().sorted().limit(101).toList();
        if(names.size()>100)return null; // unknown, never a truncated removal decision
        return "["+names.stream().map(OrionBridge::quote).collect(java.util.stream.Collectors.joining(","))+"]";
    }
    /** Signed, bounded queries for previously observed authenticated Java and unlinked Floodgate identities.
     * Runs on the HTTP worker; LuckPerms storage loading is asynchronous. */
    String rankQuery(String body){
        if(!offlineReconciliation)return "{\"result\":\"DISABLED\"}";
        String[] requested=body.split("\\n",-1);
        if(requested.length<1||requested.length>4||new HashSet<>(Arrays.asList(requested)).size()!=requested.length)throw new IllegalArgumentException("Invalid rank query");
        Map<String,UUID> ids=new LinkedHashMap<>();
        Set<String> seen=new HashSet<>();
        for(String line:requested){
            String[] fields=line.split("\\|",-1);
            String id=fields[0];
            if(!SanctionState.validIdentity(id)||!seen.add(id)||fields.length!=1&&fields.length!=3)throw new IllegalArgumentException("Invalid rank identity");
            UUID uuid;
            if(fields.length==3){
                uuid=observedRankUuid(id,fields[1],fields[2]);
            }else if(id.startsWith("java:")||id.startsWith("bedrock:"))uuid=rankUuid(id);
            else uuid=null;
            if(uuid!=null&&observedSessionMatches(id,uuid))ids.put(id,uuid);
        }
        record RankView(String primary,String direct){}
        Map<String,java.util.concurrent.CompletableFuture<RankView>> queries=new LinkedHashMap<>();
        for(var entry:ids.entrySet()){
            String id=entry.getKey();UUID uuid=entry.getValue();
            User cached=api.getUserManager().getUser(uuid);
            if(cached!=null){queries.put(id,java.util.concurrent.CompletableFuture.completedFuture(new RankView(cached.getPrimaryGroup(),directGroups(cached))));continue;}
            if(!rankSlots.tryAcquire())continue;
            try{
                queries.put(id,api.getUserManager().loadUser(uuid).handle((user,error)->{
                    try{return error==null&&user!=null?new RankView(user.getPrimaryGroup(),directGroups(user)):null;}
                    finally{
                        try{if(user!=null)api.getUserManager().cleanupUser(user);}finally{rankSlots.release();}
                    }
                }));
            }catch(RuntimeException e){rankSlots.release();}
        }
        try{java.util.concurrent.CompletableFuture.allOf(queries.values().toArray(java.util.concurrent.CompletableFuture[]::new)).get(2,java.util.concurrent.TimeUnit.SECONDS);}
        catch(InterruptedException e){Thread.currentThread().interrupt();}
        catch(java.util.concurrent.ExecutionException|java.util.concurrent.TimeoutException ignored){}
        List<String> rows=new ArrayList<>(),directRows=new ArrayList<>();
        for(var e:queries.entrySet())if(e.getValue().isDone()&&!e.getValue().isCompletedExceptionally()){
            RankView view=e.getValue().getNow(null);
            if(view!=null&&view.primary()!=null&&view.primary().matches("[a-z0-9_-]{1,40}")&&observedSessionMatches(e.getKey(),ids.get(e.getKey()))){rows.add(OrionBridge.quote(e.getKey())+":"+OrionBridge.quote(view.primary()));if(view.direct()!=null)directRows.add(OrionBridge.quote(e.getKey())+":"+view.direct());}
        }
        return "{\"result\":\"OK\",\"groups\":{"+String.join(",",rows)+"},\"directGroups\":{"+String.join(",",directRows)+"}}";
    }
    private boolean observedSessionMatches(String identity,UUID uuid){
        var gate=plugin.verification();
        if(gate==null)return false;
        var s=gate.session(uuid);
        return s==null||identity.equals(s.identity());
    }
    private UUID observedRankUuid(String identity,String raw,String observedAt){
        if(!observedOffline||!raw.matches("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")||!observedAt.matches("[0-9]{1,16}"))return null;
        long seen=Long.parseLong(observedAt),now=System.currentTimeMillis();
        if(seen>now+5000L||now-seen>86400000L)return null;
        UUID uuid=UUID.fromString(raw);
        if(uuid.getMostSignificantBits()==0&&uuid.getLeastSignificantBits()==0)return null;
        if(identity.startsWith("authme:")){
            if(authmeRealm.isBlank()||!identity.startsWith("authme:"+authmeRealm+":")||!plugin.getServer().getPluginManager().isPluginEnabled("AuthMe"))return null;
        }else if(identity.startsWith("bedrock:")){
            // A wrong canonical XUID UUID is never eligible as an observed mapping.
            if(uuid.getMostSignificantBits()==0||rankUuid(identity)==null)return null;
        }else return null;
        return observedSessionMatches(identity,uuid)?uuid:null;
    }
    private UUID rankUuid(String id){
        if(id.startsWith("java:")){
            String hex=id.substring(5);
            UUID uuid=UUID.fromString(hex.substring(0,8)+"-"+hex.substring(8,12)+"-"+hex.substring(12,16)+"-"+hex.substring(16,20)+"-"+hex.substring(20));
            return uuid.version()==4&&uuid.variant()==2?uuid:null;
        }
        // Never infer an authenticated identity from a name or prefix. The host
        // sends only previously verified matching identity/UUID observations.
        var flood=plugin.getServer().getPluginManager().getPlugin("floodgate");
        if(flood==null||!flood.isEnabled())return null;
        try{
            Class<?> type=Class.forName("org.geysermc.floodgate.api.FloodgateApi",true,flood.getClass().getClassLoader());
            Object api=type.getMethod("getInstance").invoke(null);
            Object value=type.getMethod("createJavaPlayerId",long.class).invoke(api,Long.parseUnsignedLong(id.substring(8)));
            if(!(value instanceof UUID uuid)||uuid.getMostSignificantBits()!=0||uuid.getLeastSignificantBits()!=Long.parseUnsignedLong(id.substring(8)))return null;
            return floodgateUnlinked(type,api,uuid,flood.getClass().getClassLoader())?uuid:null;
        }catch(ReflectiveOperationException|RuntimeException|LinkageError e){return null;}
    }
    private boolean floodgateUnlinked(Class<?> apiType,Object api,UUID uuid,ClassLoader loader){
        // Only local linking providers can authoritatively answer offline. A
        // global-only provider or a failed lookup is UNKNOWN, never a rank change.
        try{
            Object link=apiType.getMethod("getPlayerLink").invoke(api);
            if(link==null)return false;
            Class<?> type=Class.forName("org.geysermc.floodgate.api.link.PlayerLink",true,loader);
            Object enabled=type.getMethod("isEnabled").invoke(link);
            if(Boolean.FALSE.equals(enabled))return true;
            if(!Boolean.TRUE.equals(enabled))return false;
            if(type.getMethod("getName").invoke(link)==null||!providerSlots.tryAcquire())return false;
            boolean handedOff=false;
            try{
                Object result=type.getMethod("getLinkedPlayer",UUID.class).invoke(link,uuid);
                if(!(result instanceof java.util.concurrent.CompletableFuture<?> future))return false;
                var bounded=future.whenComplete((v,e)->providerSlots.release());handedOff=true;
                return bounded.get(300,java.util.concurrent.TimeUnit.MILLISECONDS)==null;
            }finally{if(!handedOff)providerSlots.release();}
        }catch(InterruptedException e){Thread.currentThread().interrupt();return false;}
        catch(ReflectiveOperationException|java.util.concurrent.ExecutionException|java.util.concurrent.TimeoutException|RuntimeException|LinkageError e){return false;}
    }
    private boolean safe(String name,Set<String> seen,int depth){
        if(depth>12||!seen.add(name)||!groups.contains(name)||Set.of("admin","administrator","owner","op","operator","staff","moderator","developer").contains(name.toLowerCase(Locale.ROOT)))return false;
        Group group=api.getGroupManager().getGroup(name);
        if(group==null)return false;
        try{
            for(Node node:group.getNodes()){
                if(!node.getValue())continue;
                if(node instanceof InheritanceNode inheritance){if(!safe(inheritance.getGroupName(),seen,depth+1))return false;continue;}
                String key=node.getKey().toLowerCase(Locale.ROOT);
                if(key.startsWith("prefix.")||key.startsWith("suffix.")||key.startsWith("meta.")||key.startsWith("weight."))continue;
                if(key.contains("*")||key.startsWith("luckperms.")||key.startsWith("minecraft.command.")||key.startsWith("bukkit.command.")||key.startsWith("worldedit.")||key.startsWith("fawe.")||key.startsWith("orionbridge.")||!permissions.contains(key))return false;
            }
            return true;
        }finally{seen.remove(name);}
    }
    void sync(Player player,Set<String> desired,long until){
        UUID id=player.getUniqueId();User user=api.getUserManager().getUser(id);if(user==null)return;
        long now=System.currentTimeMillis();
        var active=owned.computeIfAbsent(id,k->new HashMap<>());
        // Validate group inheritance each renewal, but avoid replacing unchanged
        // transient nodes while sufficient authorized lifetime remains.
        Map<String,String> valid=new HashMap<>();
        if(until>now)for(String token:desired)if(allowedToken(token))valid.put(groupName(token),token);
        Set<String> safeDesired=valid.keySet();
        authorizedTokens.put(id,valid);
        for(var it=active.entrySet().iterator();it.hasNext();){
            var entry=it.next();var node=entry.getValue();
            boolean stillOwned=user.transientData().toCollection().contains(node);
            long expiry=node.getExpiry()==null?0:node.getExpiry().toEpochMilli();
            if(stillOwned&&safeDesired.contains(entry.getKey())&&expiry<=until&&expiry-now>=Math.min(20000L,Math.max(1000L,(until-now)/2)))continue;
            if(stillOwned)user.transientData().remove(node);
            it.remove();
        }
        for(String name:safeDesired){
            if(active.containsKey(name))continue;
            var node=InheritanceNode.builder(name).expiry(Instant.ofEpochMilli(until)).build();
            boolean existing=user.getNodes().stream().anyMatch(n->n instanceof InheritanceNode i&&i.getGroupName().equals(name)&&i.getValue()&&!i.hasExpired());
            if(!existing&&user.transientData().add(node).wasSuccessful())active.put(name,node);
        }
        if(active.isEmpty()){owned.remove(id);authorizedTokens.remove(id);}
    }
    void clear(UUID id){
        authorizedTokens.remove(id);dirty.remove(id);var active=owned.remove(id);User user=api.getUserManager().getUser(id);
        if(active!=null&&user!=null)for(var node:active.values())user.transientData().remove(node);
    }
    @Override public void close(){rankTask.cancel();rankSubscription.close();groupSubscription.close();for(UUID id:List.copyOf(owned.keySet()))clear(id);dirty.clear();authorizedTokens.clear();}
}
