package dev.thihup.caleb.example.piranha;

import jakarta.ejb.Remove;
import jakarta.ejb.Stateful;

import java.util.ArrayList;
import java.util.List;

@Stateful
public class ShoppingCartBean {

    private final List<String> items = new ArrayList<>();

    public void addItem(String item) {
        items.add(item);
    }

    @Remove
    public String checkout() {
        return String.join(",", items);
    }
}
