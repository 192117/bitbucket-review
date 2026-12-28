package dev.bbreview;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static dev.bbreview.Bitbucket.*;

/** /review pages contain entire threads, including already public comments. */
final class ApiDrafts {
    private final Map<Long,Draft> drafts = new TreeMap<>();
    private final String user;
    private final long target;
    private final boolean deleting;

    ApiDrafts(Person me, long target, boolean deleting) {
        user = me.slug();
        this.target = target;
        this.deleting = deleting;
    }

    void accept(JsonElement value) throws IOException {
        if (!value.isJsonObject()) throw malformed();
        JsonObject root = value.getAsJsonObject();
        if (!read(root,0,"",null,0)) throw malformed();
    }

    private boolean read(JsonObject message,long parent,String replyTo,Anchor location,int depth) throws IOException {
        long id = number(message,"id");
        if (depth>64 || id<=0) throw malformed();
        JsonObject explicit = obj(message,"parent");
        if (number(explicit,"id")>0) {
            if (parent!=0 && parent!=number(explicit,"id")) throw malformed();
            parent = number(explicit,"id");
            if (replyTo.isBlank()) replyTo = person(obj(explicit,"author"),"").name();
            if (location==null && !obj(explicit,"anchor").isEmpty()) location = ApiThreads.anchor(obj(explicit,"anchor"));
        }
        // Even a non-pending reply must protect its parent from deletion.
        if (deleting && parent==target)
            throw new IOException("У черновика есть ответы. Удаление остановлено.");
        if (id==target) {
            if (!"PENDING".equals(str(message,"state")) || (message.has("pending") && !flag(message,"pending")))
                throw new IOException("Статус черновика не подтверждён. Обновите PR.");
            JsonObject operations = obj(message,"permittedOperations");
            if (deleting && operations.has("deletable") && !flag(operations,"deletable"))
                throw new IOException("Bitbucket запретил удаление этого черновика.");
            if (!deleting && operations.has("editable") && !flag(operations,"editable"))
                throw new IOException("Bitbucket запретил изменение этого черновика.");
        }
        JsonObject anchor = obj(message,"anchor");
        if (!anchor.isEmpty()) location = ApiThreads.anchor(anchor);
        Person author = person(obj(message,"author"),"");
        boolean found = ApiThreads.pending(message);
        if (found) {
            if (!author.slug().equalsIgnoreCase(user) || !str(message,"version").matches("[0-9]+")
                || str(message,"text").isBlank() || parent==id || (flag(message,"reply") && parent<=0)
                || (location==null && flag(message,"anchored"))) throw malformed();
            int version;
            try { version = Integer.parseInt(str(message,"version")); }
            catch (NumberFormatException ex) { throw malformed(); }
            Draft draft = new Draft(id,version,author.slug(),str(message,"text"),
                str(message,"severity"),parent,replyTo,location);
            Draft previous = drafts.putIfAbsent(id,draft);
            if (previous!=null && !previous.equals(draft)) throw malformed();
        }
        if (message.has("comments") && !message.get("comments").isJsonArray()) throw malformed();
        for (JsonElement reply : array(message,"comments")) {
            if (!reply.isJsonObject()) throw malformed();
            found |= read(reply.getAsJsonObject(),id,author.name(),location,depth+1);
        }
        return found;
    }

    List<Draft> result() { return List.copyOf(drafts.values()); }

    private static IOException malformed() {
        return new IOException("Не удалось сверить состав черновиков. Проверьте ревью в Bitbucket.");
    }
}
