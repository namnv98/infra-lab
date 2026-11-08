package vn.namnv.demo.lib;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class GreetingTest {
    @Test void withName()  { assertEquals("Xin chào, Nam!", Greeting.of("nam")); }
    @Test void trims()     { assertEquals("Xin chào, An!", Greeting.of("  an ")); }
    @Test void blankName() { assertEquals("Xin chào, bạn!", Greeting.of(" ")); }
    @Test void nullName()  { assertEquals("Xin chào, bạn!", Greeting.of(null)); }
}
