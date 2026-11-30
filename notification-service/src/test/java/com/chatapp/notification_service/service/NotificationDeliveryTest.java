package com.chatapp.notification_service.service;

import com.google.firebase.messaging.*;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class NotificationDeliveryTest {
    @Test void disabledPushDoesNotLookUpDevices() {
        var bindings = mock(FcmService.class);
        var service = new NotificationService();
        ReflectionTestUtils.setField(service,"fcmService",bindings);
        service.sendChatNotification("A","B","hello","room");
        verifyNoInteractions(bindings);
    }

    @Test void deliveryUsesVerifiedBindingAndAcceptsMissingOptionalFields() throws Exception {
        var bindings = mock(FcmService.class);
        when(bindings.getToken("A")).thenReturn("fixture-device");
        var service = new NotificationService();
        ReflectionTestUtils.setField(service,"enabled",true);
        ReflectionTestUtils.setField(service,"fcmService",bindings);
        var messaging = mock(FirebaseMessaging.class);
        try (var firebase = mockStatic(FirebaseMessaging.class)) {
            firebase.when(FirebaseMessaging::getInstance).thenReturn(messaging);
            service.sendChatNotification("A",null,null,null);
            verify(messaging).send(any(Message.class));
            service.sendChatNotification("unregistered","B","x","room");
            verifyNoMoreInteractions(messaging);
        }
    }

    @Test void redisBindingsExpireAndAreLookedUpForTheSameUser() {
        var redis = mock(StringRedisTemplate.class);
        var service = new FcmService(redis);
        service.saveToken("A","device");
        verify(redis).execute(any(RedisScript.class),eq(List.of("verified-push:user:A","verified-push:device:device")),
                eq("device"),eq("A"),eq("2592000"));
        when(redis.execute(any(RedisScript.class),eq(List.of("verified-push:user:A")),eq("verified-push:device:"),eq("A"))).thenReturn("device");
        assertThat(service.getToken("A")).isEqualTo("device");
    }
}
