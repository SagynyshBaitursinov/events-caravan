package dev.baitursinov.caravan.autoconfigure.sqs;

public class SqsQueuesSetupException extends RuntimeException {

  public SqsQueuesSetupException(String message) {
    super(message);
  }

  public SqsQueuesSetupException(String message, Throwable cause) {
    super(message, cause);
  }
}
