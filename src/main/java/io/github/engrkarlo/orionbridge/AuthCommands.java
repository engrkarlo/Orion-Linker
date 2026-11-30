package io.github.engrkarlo.orionbridge;

import java.util.Locale;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;

/** Only exempt authentication commands actually owned by the installed AuthMe plugin. */
final class AuthCommands {
    private AuthCommands(){}
    private static final java.util.concurrent.atomic.AtomicLong LAST_WARNING=new java.util.concurrent.atomic.AtomicLong();
    static boolean allowed(Server server,Command command){
        if(!(command instanceof PluginIdentifiableCommand owned))return false;
        Plugin auth=server.getPluginManager().getPlugin("AuthMe");
        return auth!=null&&auth.isEnabled()&&owned.getPlugin()==auth&&authenticationName(command.getName());
    }
    /** Log only a fixed message, never authentication arguments or passwords. */
    static void warnIfUnresolved(OrionBridge plugin,String label){
        if(!authenticationName(label)||!plugin.getServer().getPluginManager().isPluginEnabled("AuthMe"))return;
        long now=System.currentTimeMillis(),previous=LAST_WARNING.get();
        if(now-previous>=30000&&LAST_WARNING.compareAndSet(previous,now))plugin.getLogger().warning("Authentication command was not resolved to enabled AuthMe. Check command aliases or conflicts; try /authme:login or /authme:register.");
    }
    static boolean authenticationName(String canonical){
        String name=canonical.toLowerCase(Locale.ROOT);
        if(name.startsWith("authme:"))name=name.substring(7);
        return switch(name){case "login","register","l","reg"->true;default->false;};
    }
}
