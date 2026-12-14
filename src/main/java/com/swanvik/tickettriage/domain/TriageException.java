package com.swanvik.tickettriage.domain;

public abstract class TriageException extends RuntimeException {
    protected TriageException(String message) {
        super(message);
    }

    protected TriageException(String message, Throwable cause) {
        super(message, cause);
    }

    public static final class TicketNotFoundException extends TriageException {
        public TicketNotFoundException(String externalTicketId) {
            super("Ticket not found: " + externalTicketId);
        }
    }

    public static final class InvalidTriageOutputException extends TriageException {
        public InvalidTriageOutputException(String message) {
            super(message);
        }

        public InvalidTriageOutputException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static final class ModelUnavailableException extends TriageException {
        public ModelUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
