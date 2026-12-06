package dev.thihup.caleb.tck.cdi;

import org.jboss.cdi.tck.spi.Beans;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.reflect.Proxy;

public class CdiTckBeansImpl implements Beans {

    @Override
    public boolean isProxy(Object instance) {
        if (instance == null) {
            return false;
        }
        String name = instance.getClass().getName();
        return Proxy.isProxyClass(instance.getClass())
                || name.contains("$Proxy$")
                || name.contains("$$Owb");
    }

    @Override
    public byte[] passivate(Object instance) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(instance);
        }
        return baos.toByteArray();
    }

    @Override
    public Object activate(byte[] bytes) throws IOException, ClassNotFoundException {
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            return ois.readObject();
        }
    }
}
