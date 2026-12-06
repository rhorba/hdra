package ma.hdra.messaging.application;

import java.util.Optional;
import ma.hdra.messaging.MessageBodies;
import org.springframework.stereotype.Service;

@Service
class MessageBodiesService implements MessageBodies {

    private final BodyCipher cipher;

    MessageBodiesService(BodyCipher cipher) {
        this.cipher = cipher;
    }

    @Override
    public Optional<String> open(String conversationId, byte[] bodyEnc, int keyVersion) {
        try {
            return Optional.of(cipher.open(conversationId, bodyEnc, keyVersion));
        } catch (IllegalStateException unreadable) {
            return Optional.empty();
        }
    }
}
