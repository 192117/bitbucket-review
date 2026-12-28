package dev.bbreview;

import java.util.List;

public final class AttachmentTest {
    private static final Connection SERVER=new Connection("https://git.example.invalid/ctx","PROJ","demo","me",false,"","");
    private static final String WEB="/ctx/projects/PROJ/repos/demo/attachments/";
    private static final String REST="/ctx/rest/api/1.0/projects/PROJ/repos/demo/attachments/";

    public static void main(String[] args) {
        for (String link : List.of("attachment:11/22",WEB+"22",REST+"22",REST.replace("1.0","latest")+"22",
            "https://git.example.invalid"+WEB+"22","https://GIT.EXAMPLE.INVALID:443"+REST+"22",
            "projects/proj/repos/Demo/attachments/22","rest/api/latest/projects/PROJ/repos/demo/attachments/22")) {
            Attachment file=Attachment.parse(SERVER,11,link);
            assert new Attachment("22","").equals(file) : link;
        }
        assert new Attachment("22","Фото 1.png").equals(Attachment.parse(SERVER,11,WEB+"22/Фото%201.png"));
        assert Attachment.parse(SERVER,0,"attachment:11/22")==null;
        assert Attachment.parse(SERVER,11,null)==null;
        for (String link : List.of("","attachment:12/22","attachment:11","attachment:11/22/23",
            "attachment:11/../../22","attachment:11/22?url=https://other","attachment:11/22#x","attachment:11/0001",
            WEB+"0",WEB+"-5",WEB+"2/metadata/x",WEB+"3/../23",WEB+"3/%2E%2E",WEB+"3/%2Ftest.png",
            WEB+"1/te%5Cst",WEB+"1/bad%0D%0A.png",WEB+"1/%252e%252e",REST+"2%2fother",
            WEB.replace("demo","evil")+"22",WEB.replace("PROJ","OTHER")+"22",
            "//git.example.invalid"+WEB+"22", "https://other.invalid"+WEB+"22","https://git.example.invalid:444"+WEB+"22",
            "https://me@git.example.invalid"+WEB+"22","https://git.example.invalid@other.invalid"+WEB+"22",
            "http://git.example.invalid"+WEB+"22", "file:"+WEB+"22", "data:image/png;base64,ABCD",
            WEB.replace("ctx","other")+"22",REST+"22?next=abc",WEB+"22#fragment",WEB+"9223372036854775808")) {
            assert Attachment.parse(SERVER,11,link)==null : link;
        }
        assert Attachment.validName("Проект 123.снимок.png");
        for (String name : List.of("",".","..","/foo","a\\b","foo:bar","test\".png","../tmp","a\r\nb.txt",
            "trailing ","\u202Efile.png","а".repeat(128))) assert !Attachment.validName(name) : name;
        System.out.println("AttachmentTest OK");
    }
}
