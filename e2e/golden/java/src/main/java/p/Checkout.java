package p;

public class Checkout {
    public void complete(Payment payment) {
        payment.charge(100);
    }
}
