package dev.thihup.caleb.example.piranha;

import jakarta.ejb.EJBAccessException;
import jakarta.ejb.NoSuchEJBException;
import jakarta.enterprise.inject.spi.CDI;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.Serial;

public class EjbDemoServlet extends HttpServlet {

    @Serial
    private static final long serialVersionUID = 1L;

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        resp.setContentType("text/plain;charset=UTF-8");
        GreetingService greetingService = CDI.current().select(GreetingService.class).get();
        String path = req.getPathInfo() != null ? req.getPathInfo() : "/hello";

        switch (path) {
            case "/hello" -> {
                String name = req.getParameter("name");
                resp.getWriter().write(greetingService.greet(name != null ? name : "Piranha"));
            }
            case "/admin" -> {
                try {
                    resp.getWriter().write(greetingService.adminSummary());
                } catch (EJBAccessException ex) {
                    resp.setStatus(HttpServletResponse.SC_FORBIDDEN);
                    resp.getWriter().write("FORBIDDEN: " + ex.getMessage());
                }
            }
            case "/cart" -> {
                ShoppingCartBean cart = CDI.current().select(ShoppingCartBean.class).get();
                cart.addItem("book");
                cart.addItem("coffee");
                String summary = cart.checkout();
                boolean removed = false;
                try {
                    cart.addItem("after-remove");
                } catch (NoSuchEJBException expected) {
                    removed = true;
                }
                resp.getWriter().write("items=" + summary + " | removed=" + removed);
            }
            default -> {
                resp.setStatus(HttpServletResponse.SC_NOT_FOUND);
                resp.getWriter().write("Unknown endpoint: " + path);
            }
        }
    }
}
