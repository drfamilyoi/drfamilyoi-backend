package com.dfoi.drfamilyoi.service;

import com.dfoi.drfamilyoi.consultation.*;
import com.dfoi.drfamilyoi.dto.request.ConsultationMessageRequest;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Stateful injected store models the contract; it does not establish PostgreSQL correctness. */
class ConsultationChatServiceTest {
    final UUID actor=UUID.randomUUID(),peer=UUID.randomUUID(),session=UUID.randomUUID(),message=UUID.randomUUID();
    final ObjectMapper json=new ObjectMapper();
    final ConsultationChatNotificationService notifications=mock(ConsultationChatNotificationService.class);
    final FakeStore store=new FakeStore();
    final ConsultationChatService service=new ConsultationChatService(store,notifications,json);
    Jwt jwt(UUID id) { return Jwt.withTokenValue("synthetic").header("alg","RS256").subject(id.toString()).build(); }
    class FakeStore implements ConsultationRepository {
        final Map<UUID,Map<String,Object>> messages=new LinkedHashMap<>();
        String state="ACTIVE";
        Map<String,Object> lastArgs;
        public synchronized JsonNode call(String op,UUID sender,Map<String,Object> args) {
            lastArgs=args;
            UUID id=(UUID)args.get("messageId");Map<String,Object> existing=messages.get(id);
            if (existing!=null && (!existing.get("senderId").equals(sender)||!existing.get("sessionId").equals(args.get("id"))
                    ||!existing.get("content").equals(args.get("content"))))
                return json.valueToTree(Map.of("code",4014,"httpStatus",409,"message","message UUID conflict"));
            if(existing==null && !state.equals("ACTIVE"))
                return json.valueToTree(Map.of("code",4013,"httpStatus",409,"message","session is not ACTIVE"));
            boolean duplicate=existing!=null;
            if(!duplicate) {
                existing=Map.of("id",id,"sessionId",args.get("id"),"senderId",sender,"content",args.get("content"),
                        "messageType",args.containsKey("attachmentIds")?"ATTACHMENT":"TEXT","sequence",Integer.toString(messages.size()+1),"createdAt","2026-10-11T00:00:00Z");
                messages.put(id,existing);
            }
            return json.valueToTree(Map.of("code",0,"data",Map.of("message",existing,"duplicate",duplicate,
                    "session",Map.of("id",session,"status",state),"serverNow","2026-10-11T00:00:01Z")));
        }
    }
    @Test void retryAcrossCompletionUsesSameUuidAndNeverCreatesSecondMessage() {
        var request=new ConsultationMessageRequest(message.toString(),"Synthetic text",null);
        var first=service.send(jwt(actor),session.toString(),request);
        store.state="COMPLETED";
        var retry=service.send(jwt(actor),session.toString(),request);
        assertFalse(first.duplicate());assertTrue(retry.duplicate());assertEquals(first.message(),retry.message());
        assertEquals(1,store.messages.size());assertEquals("COMPLETED",retry.session().status().name());
    }
    @Test void conflictingContentActorOrSessionNeverReturnsOrOverwritesSavedMessage() {
        service.send(jwt(actor),session.toString(),new ConsultationMessageRequest(message.toString(),"Synthetic original","TEXT"));
        for(var attempt:List.of(
                new Runnable(){public void run(){service.send(jwt(actor),session.toString(),new ConsultationMessageRequest(message.toString(),"Changed",null));}},
                new Runnable(){public void run(){service.send(jwt(peer),session.toString(),new ConsultationMessageRequest(message.toString(),"Synthetic original",null));}},
                new Runnable(){public void run(){service.send(jwt(actor),UUID.randomUUID().toString(),new ConsultationMessageRequest(message.toString(),"Synthetic original",null));}})) {
            var failure=assertThrows(ConsultationFailure.class,attempt::run);assertEquals(4014,failure.code());
        }
        assertEquals(1,store.messages.size());assertEquals("Synthetic original",store.messages.get(message).get("content"));
        verify(notifications,times(1)).tryMessage(actor,session,message);
    }
    @Test void newUuidAfterCompletionIsRejectedButExistingHistoryRemains() {
        service.send(jwt(actor),session.toString(),new ConsultationMessageRequest(message.toString(),"Synthetic text",null));
        store.state="COMPLETED";
        var failure=assertThrows(ConsultationFailure.class,()->service.send(jwt(actor),session.toString(),
                new ConsultationMessageRequest(UUID.randomUUID().toString(),"New text",null)));
        assertEquals(4013,failure.code());assertEquals(1,store.messages.size());
        verify(notifications,times(1)).tryMessage(actor,session,message);
    }
    @Test void attachmentMessageMayHaveEmptyCaptionAndForwardsDistinctIds() {
        var a=UUID.randomUUID().toString();var b=UUID.randomUUID().toString();
        var sent=service.send(jwt(actor),session.toString(),
                new ConsultationMessageRequest(message.toString(),"","ATTACHMENT",List.of(a,b,a)));
        assertEquals("ATTACHMENT",sent.message().messageType());
        assertEquals(List.of(a,b),store.lastArgs.get("attachmentIds"));
        assertEquals("",store.lastArgs.get("content"));
    }
    @Test void attachmentRulesAreCheckedBeforeTheDatabase() {
        var six=new ArrayList<String>();for(int i=0;i<6;i++)six.add(UUID.randomUUID().toString());
        for(var request:List.of(
                new ConsultationMessageRequest(message.toString(),"x","TEXT",List.of(UUID.randomUUID().toString())),
                new ConsultationMessageRequest(message.toString(),"x","ATTACHMENT",null),
                new ConsultationMessageRequest(message.toString(),"   ",null,null),
                new ConsultationMessageRequest(message.toString(),"",null,six),
                new ConsultationMessageRequest(message.toString(),"",null,List.of("not-a-uuid")))) {
            var failure=assertThrows(ConsultationFailure.class,()->service.send(jwt(actor),session.toString(),request));
            assertEquals(4001,failure.code());
        }
        assertTrue(store.messages.isEmpty());
    }
}
