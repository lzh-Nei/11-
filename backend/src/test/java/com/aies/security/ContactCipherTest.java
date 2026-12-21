package com.aies.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ContactCipherTest {
    @Test
    void readsLegacyAndEncryptedContacts() {
        String key = SecretBox.generateKey();
        for (String column : new String[]{"phone", "email"}) {
            String sample = column.equals("phone") ? "13800000000" : "demo@example.org";
            String stored = ContactCipher.encode(column, sample, key);
            assertNotEquals(sample, stored);
            assertEquals(sample, ContactCipher.decode(column, stored, key));
            assertEquals(sample, ContactCipher.decode(column, sample, key));
            assertThrows(IllegalStateException.class, () -> ContactCipher.decode(column, stored, null));
        }
    }
}
