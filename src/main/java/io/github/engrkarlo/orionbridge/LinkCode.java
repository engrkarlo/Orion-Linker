package io.github.engrkarlo.orionbridge;

import java.security.SecureRandom;
import java.util.Locale;

/** Six easy-to-type characters. Legacy in-flight 32-hex challenges are accepted. */
final class LinkCode {
    private static final String ALPHABET="0123456789abcdefghjkmnpqrstvwxyz";
    private LinkCode(){}
    static boolean valid(String value){return value!=null&&value.matches("(?:[0-9a-hjkmnp-tv-z]{6}|[a-f0-9]{32})");}
    static String generate(SecureRandom random){
        for(;;){
            var value=new StringBuilder(6);
            for(int i=0;i<6;i++)value.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
            String code=value.toString();
            if(code.matches(".*[0-9].*")&&code.matches(".*[a-z].*"))return code;
        }
    }
    static String display(String value){return value==null?"":value.toUpperCase(Locale.ROOT);}
}
