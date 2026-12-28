package dev.bbreview;

import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;

public final class ContractTest {
    public static void main(String[] args) throws Exception {
        Path fixture = Path.of(System.getProperty("review.fixtures"), "activities.json");
        var page = JsonParser.parseString(Files.readString(fixture)).getAsJsonObject();
        var parser = new ApiThreads();
        for (var event : page.getAsJsonArray("values")) parser.accept(event.getAsJsonObject());
        var notes = parser.result().notes();
        assert notes.size() == 1;
        var thread = notes.getFirst();
        assert thread.id() == 11 && thread.resolved();
        assert thread.anchor().path().equals("src/cart.py");
        assert thread.anchor().line() == 8 && thread.anchor().side().equals("TO");
        assert thread.replies().size() == 1;
        var reply = thread.replies().getFirst();
        assert reply.id() == 12 && reply.text().equals("Updated.");
    }
}
