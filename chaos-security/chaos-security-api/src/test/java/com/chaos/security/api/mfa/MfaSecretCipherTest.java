package com.chaos.security.api.mfa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/**
 * {@link MfaSecretCipher} 单元测试。
 */
class MfaSecretCipherTest {

    private static final String SECRET = "JBSWY3DPEHPK3PXP";

    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);

    /** 下沉到框架之前由业务服务写入的密文，必须一直可以解密。 */
    private static final String EXISTING =
            "enc:v1:2/ZDEo+cA8QlTYgStcED/Xvsxxws7P/yiYxz/LyPsGv98+13qogjbOnhc8k=";

    @Test
    void shouldDecryptExistingCiphertextAndRoundTrip() {
        MfaSecretCipher cipher = new MfaSecretCipher(KEY);

        assertThat(cipher.decrypt(EXISTING)).isEqualTo(SECRET);
        String encrypted = cipher.encrypt(SECRET);
        assertThat(encrypted).startsWith("enc:v1:").isNotEqualTo(cipher.encrypt(SECRET));
        assertThat(cipher.decrypt(encrypted)).isEqualTo(SECRET);
        assertThat(cipher.encrypt(encrypted)).isEqualTo(encrypted);
        assertThat(cipher.decrypt(SECRET)).isEqualTo(SECRET);
    }

    @Test
    void shouldRejectWrongKeyAndTamperedCiphertext() {
        byte[] other = new byte[32];
        Arrays.fill(other, (byte) 1);
        assertThatThrownBy(() -> new MfaSecretCipher(Base64.getEncoder().encodeToString(other)).decrypt(EXISTING))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new MfaSecretCipher(KEY).decrypt("enc:v1:AAAA"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new MfaSecretCipher("").decrypt(EXISTING))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new MfaSecretCipher("AAAA")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldKeepPlaintextWithoutKey() {
        assertThat(new MfaSecretCipher(null).encrypt(SECRET)).isEqualTo(SECRET);
        assertThat(new MfaSecretCipher("").decrypt(" ")).isNull();
    }
}
