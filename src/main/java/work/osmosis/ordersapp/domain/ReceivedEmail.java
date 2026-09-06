package work.osmosis.ordersapp.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * One email as it arrived, after the forwarding wrapper has been peeled off but before anyone has
 * decided what it means.
 *
 * <p>This is the durable record. {@link #archivePath} points at the untouched bytes on disk, and
 * {@link #extractorVersion} records which generation of the rules last looked at this row — bump
 * the rules, and every row below the current version can be replayed from its archive.
 */
@Entity
@Table(
        name = "received_email",
        indexes = {
            @Index(name = "idx_received_message_id", columnList = "messageId"),
            @Index(name = "idx_received_status", columnList = "status"),
            @Index(name = "idx_received_at", columnList = "receivedAt")
        })
public class ReceivedEmail {

    /** What the pipeline currently believes an email is. */
    public enum Status {
        /** Archived and parsed, not yet classified. */
        NEW,
        /** Classified as a real order email and projected onto the timeline. */
        ORDER,
        /** Deliberately not an order — a newsletter, a receipt for nothing, a misfiled notice. */
        IGNORED,
        /** Parsing or extraction threw; the archive is intact and can be replayed. */
        ERROR
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * The original message's {@code Message-ID}. The dedup key for a literally re-sent email: if
     * the same one is forwarded twice, the second arrival updates this row rather than making a
     * second one. Orders that span several different emails are de-duplicated separately, on the
     * order number, because those are genuinely different messages about one purchase.
     */
    @Column(length = 400)
    private String messageId;

    @Column(length = 1000)
    private String subject;

    @Column(length = 400)
    private String senderName;

    @Column(length = 400)
    private String senderAddress;

    /** When the retailer sent it — the date on the original message, not on the forward. */
    private Instant sentAt;

    /** When this service took delivery of it. */
    private Instant receivedAt;

    /** Path of the verbatim {@code .eml}, relative to the data directory. */
    @Column(length = 500)
    private String archivePath;

    /** Readable text of the message: the plain-text part, or the HTML flattened into text. */
    @Lob
    @Column(length = 1_000_000)
    private String bodyText;

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private Status status = Status.NEW;

    /** Why this was set aside, in words, so a wrong call can be understood rather than guessed at. */
    @Column(length = 500)
    private String statusReason;

    /** Generation of the extraction rules that last read this email. */
    private int extractorVersion;

    protected ReceivedEmail() {
        // for JPA
    }

    public ReceivedEmail(
            String messageId,
            String subject,
            String senderName,
            String senderAddress,
            Instant sentAt,
            Instant receivedAt,
            String archivePath,
            String bodyText) {
        this.messageId = messageId;
        this.subject = subject;
        this.senderName = senderName;
        this.senderAddress = senderAddress;
        this.sentAt = sentAt;
        this.receivedAt = receivedAt;
        this.archivePath = archivePath;
        this.bodyText = bodyText;
    }

    public Long getId() {
        return id;
    }

    public String getMessageId() {
        return messageId;
    }

    public String getSubject() {
        return subject;
    }

    public String getSenderName() {
        return senderName;
    }

    public String getSenderAddress() {
        return senderAddress;
    }

    public Instant getSentAt() {
        return sentAt;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }

    public String getArchivePath() {
        return archivePath;
    }

    public String getBodyText() {
        return bodyText;
    }

    public Status getStatus() {
        return status;
    }

    public String getStatusReason() {
        return statusReason;
    }

    public int getExtractorVersion() {
        return extractorVersion;
    }

    public void setStatus(Status status, String reason) {
        this.status = status;
        this.statusReason = reason;
    }

    public void setExtractorVersion(int extractorVersion) {
        this.extractorVersion = extractorVersion;
    }

    /** A later copy of the same message replaces what we hold: the most recent send wins. */
    public void refreshFrom(
            String subject,
            String senderName,
            String senderAddress,
            Instant sentAt,
            Instant receivedAt,
            String archivePath,
            String bodyText) {
        this.subject = subject;
        this.senderName = senderName;
        this.senderAddress = senderAddress;
        this.sentAt = sentAt;
        this.receivedAt = receivedAt;
        this.archivePath = archivePath;
        this.bodyText = bodyText;
        this.status = Status.NEW;
        this.statusReason = null;
        this.extractorVersion = 0;
    }
}
