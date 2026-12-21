import com.aies.security.SecretBox;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** 在本地交互终端读取一个配置值，仅输出封装后的配置。 */
class SealConfig {
    public static void main(String[] args) {
        String key = System.getenv("AIES_CONFIG_MASTER_KEY");
        if (args.length != 1 || key == null || System.console() == null) {
            throw new IllegalStateException("请在终端设置 AIES_CONFIG_MASTER_KEY，参数为配置项全名");
        }
        char[] value = System.console().readPassword("Value: ");
        if (value == null) {
            return;
        }
        try {
            String data = SecretBox.seal(key, args[0], new String(value).getBytes(StandardCharsets.UTF_8));
            System.out.println("ENC(v1:" + data + ")");
        } finally {
            Arrays.fill(value, (char) 0);
        }
    }
}
