package app.whereuat.email;

public interface EmailSender {
    void send(RenderedEmail email) throws Exception;
}
