package com.alibou.whatsappclone.reminder;

import com.alibou.whatsappclone.chat.Chat;
import com.alibou.whatsappclone.chat.ChatRepository;
import com.alibou.whatsappclone.file.FileService;
import com.alibou.whatsappclone.message.Message;
import com.alibou.whatsappclone.message.MessageMapper;
import com.alibou.whatsappclone.message.MessageRepository;
import com.alibou.whatsappclone.message.MessageRequest;
import com.alibou.whatsappclone.message.MessageResponse;
import com.alibou.whatsappclone.message.MessageService;
import com.alibou.whatsappclone.message.MessageState;
import com.alibou.whatsappclone.message.MessageType;
import com.alibou.whatsappclone.notification.Notification;
import com.alibou.whatsappclone.notification.NotificationService;
import com.alibou.whatsappclone.notification.NotificationType;
import com.alibou.whatsappclone.user.User;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.Authentication;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PriorityMessageReminderTests {

    @Mock
    private MessageRepository messageRepository;
    @Mock
    private ChatRepository chatRepository;
    @Mock
    private MessageMapper messageMapper;
    @Mock
    private NotificationService notificationService;
    @Mock
    private FileService fileService;
    @Mock
    private MessageReminderRepository reminderRepository;

    @InjectMocks
    private MessageService messageService;

    @InjectMocks
    private MessageReminderScheduler reminderScheduler;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldSerializeAndDeserializeIsPriorityProperty() throws Exception {
        String json = """
                {
                  "chatId": "chat-1",
                  "senderId": "u1",
                  "receiverId": "u2",
                  "content": "Urgent",
                  "type": "TEXT",
                  "isPriority": true,
                  "reminderIntervalMinutes": 15,
                  "reminderMaxRepeats": 3
                }
                """;

        MessageRequest req = objectMapper.readValue(json, MessageRequest.class);
        assertTrue(req.isPriority());
        assertEquals(15, req.getReminderIntervalMinutes());
        assertEquals(3, req.getReminderMaxRepeats());

        MessageResponse resp = MessageResponse.builder()
                .id(1L)
                .isPriority(true)
                .build();
        assertTrue(objectMapper.writeValueAsString(resp).contains("\"isPriority\":true"));

        Notification notification = Notification.builder()
                .chatId("chat-1")
                .isPriority(true)
                .build();
        assertTrue(objectMapper.writeValueAsString(notification).contains("\"isPriority\":true"));
    }

    @Test
    void shouldCreateReminderWhenSavingPriorityMessage() {
        Chat chat = buildChat("chat-1", "u1", "u2");
        when(chatRepository.findById("chat-1")).thenReturn(Optional.of(chat));
        when(messageRepository.save(any(Message.class))).thenAnswer(inv -> {
            Message m = inv.getArgument(0);
            m.setId(42L);
            return m;
        });

        MessageRequest req = MessageRequest.builder()
                .chatId("chat-1")
                .senderId("u1")
                .receiverId("u2")
                .content("Please review")
                .type(MessageType.TEXT)
                .isPriority(true)
                .reminderIntervalMinutes(15)
                .reminderMaxRepeats(3)
                .build();

        messageService.saveMessage(req);

        ArgumentCaptor<MessageReminder> reminderCaptor = ArgumentCaptor.forClass(MessageReminder.class);
        verify(reminderRepository).save(reminderCaptor.capture());
        MessageReminder saved = reminderCaptor.getValue();
        assertEquals(42L, saved.getMessageId());
        assertEquals(15, saved.getIntervalMinutes());
        assertEquals(3, saved.getRemainingRepeats());
        assertEquals(0, saved.getTotalIterationsSent());
        assertTrue(saved.isActive());

        ArgumentCaptor<Notification> notifCaptor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationService).sendNotification(eq("u2"), notifCaptor.capture());
        assertTrue(notifCaptor.getValue().isPriority());
    }

    @Test
    void shouldNotCreateReminderForNonPriorityMessage() {
        Chat chat = buildChat("chat-1", "u1", "u2");
        when(chatRepository.findById("chat-1")).thenReturn(Optional.of(chat));

        MessageRequest req = MessageRequest.builder()
                .chatId("chat-1")
                .senderId("u1")
                .receiverId("u2")
                .content("Hello")
                .type(MessageType.TEXT)
                .isPriority(false)
                .reminderIntervalMinutes(15)
                .reminderMaxRepeats(3)
                .build();

        messageService.saveMessage(req);

        ArgumentCaptor<Message> msgCaptor = ArgumentCaptor.forClass(Message.class);
        verify(messageRepository).save(msgCaptor.capture());
        assertFalse(msgCaptor.getValue().isPriority());
        assertNull(msgCaptor.getValue().getReminderIntervalMinutes());
        assertNull(msgCaptor.getValue().getReminderMaxRepeats());
        verify(reminderRepository, never()).save(any());
    }

    @Test
    void shouldDeactivateRemindersWhenChatMarkedSeen() {
        Chat chat = buildChat("chat-1", "u1", "u2");
        when(chatRepository.findById("chat-1")).thenReturn(Optional.of(chat));
        Authentication auth = mock(Authentication.class);
        when(auth.getName()).thenReturn("u2");

        messageService.setMessagesToSeen("chat-1", auth);

        verify(messageRepository).setMessagesToSeenByChatId("chat-1", MessageState.SEEN);
        verify(reminderRepository).deactivateAllForChatAndReceiver("chat-1", "u2");
    }

    @Test
    void shouldSendReminderAndUpdateCountsUntilExhausted() {
        Chat chat = buildChat("chat-1", "u1", "u2");
        Message message = new Message();
        message.setId(42L);
        message.setContent("Server down");
        message.setType(MessageType.TEXT);
        message.setState(MessageState.SENT);

        MessageReminder reminder = MessageReminder.builder()
                .id(1L)
                .messageId(42L)
                .chatId("chat-1")
                .senderId("u1")
                .receiverId("u2")
                .intervalMinutes(15)
                .remainingRepeats(1)
                .totalIterationsSent(2)
                .nextRunAt(LocalDateTime.now().minusMinutes(1))
                .active(true)
                .build();

        when(reminderRepository.findByActiveTrueAndNextRunAtLessThanEqual(any(LocalDateTime.class)))
                .thenReturn(List.of(reminder));
        when(messageRepository.findById(42L)).thenReturn(Optional.of(message));
        when(chatRepository.findById("chat-1")).thenReturn(Optional.of(chat));

        reminderScheduler.processReminders();

        ArgumentCaptor<Notification> notifCaptor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationService).sendNotification(eq("u2"), notifCaptor.capture());
        assertEquals(NotificationType.PRIORITY_REMINDER, notifCaptor.getValue().getType());
        assertEquals("[Reminder 3] Server down", notifCaptor.getValue().getContent());
        assertEquals(3, notifCaptor.getValue().getReminderIteration());
        assertTrue(notifCaptor.getValue().isPriority());

        assertEquals(3, reminder.getTotalIterationsSent());
        assertEquals(0, reminder.getRemainingRepeats());
        assertFalse(reminder.isActive());
        verify(reminderRepository).save(reminder);
    }

    @Test
    void shouldDeactivateReminderIfMessageAlreadySeen() {
        Message message = new Message();
        message.setId(42L);
        message.setState(MessageState.SEEN);

        MessageReminder reminder = MessageReminder.builder()
                .id(1L)
                .messageId(42L)
                .chatId("chat-1")
                .senderId("u1")
                .receiverId("u2")
                .intervalMinutes(15)
                .remainingRepeats(3)
                .totalIterationsSent(0)
                .nextRunAt(LocalDateTime.now().minusMinutes(1))
                .active(true)
                .build();

        when(reminderRepository.findByActiveTrueAndNextRunAtLessThanEqual(any(LocalDateTime.class)))
                .thenReturn(List.of(reminder));
        when(messageRepository.findById(42L)).thenReturn(Optional.of(message));

        reminderScheduler.processReminders();

        verify(notificationService, never()).sendNotification(any(), any());
        assertFalse(reminder.isActive());
        verify(reminderRepository).save(reminder);
    }

    private Chat buildChat(String chatId, String senderId, String recipientId) {
        User sender = new User();
        sender.setId(senderId);
        sender.setFirstName("Alice");
        sender.setLastName("Smith");

        User recipient = new User();
        recipient.setId(recipientId);
        recipient.setFirstName("Bob");
        recipient.setLastName("Jones");

        Chat chat = new Chat();
        chat.setId(chatId);
        chat.setSender(sender);
        chat.setRecipient(recipient);
        return chat;
    }
}
