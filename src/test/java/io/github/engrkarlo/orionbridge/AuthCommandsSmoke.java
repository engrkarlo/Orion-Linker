package io.github.engrkarlo.orionbridge;

public final class AuthCommandsSmoke {
    public static void main(String[] args){
        for(String name:new String[]{"login","register","l","reg","authme:register","AuthMe:LOGIN"})
            if(!AuthCommands.authenticationName(name))throw new AssertionError(name);
        for(String name:new String[]{"authme","unregister","logout","other:register","authme:admin","authme:other:login"})
            if(AuthCommands.authenticationName(name))throw new AssertionError(name);
    }
}
