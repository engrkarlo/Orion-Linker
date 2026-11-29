package io.github.engrkarlo.orionbridge;

import java.util.Locale;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;

/** Only exempt authentication commands actually owned by the installed AuthMe plugin. */
final class AuthCommands {
    private AuthCommands(){}
    static boolean allowed(Server server,Command command){
        if(!(command instanceof PluginIdentifiableCommand owned))return false;
        Plugin auth=server.getPluginManager().getPlugin("AuthMe");
        return auth!=null&&auth.isEnabled()&&owned.getPlugin()==auth&&authenticationName(command.getName());
    }
    static boolean authenticationName(String canonical){
        String name=canonical.toLowerCase(Locale.ROOT);
        if(name.startsWith("authme:"))name=name.substring(7);
        return switch(name){case "login","register","l","reg"->true;default->false;};
    }
}
