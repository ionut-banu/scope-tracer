package com.ionutbanu.scopetracer.agent;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * The part of the JVM's class-file format check that a ByteBuddy advice can break, applied to a
 * class file before the JVM sees it (issue #131): every {@code Code} attribute's length, and every
 * entry of its exception table. HotSpot's parser refuses a class that breaks one of these with a
 * {@code ClassFormatError}, and refuses it even for the bootstrap loader, which skips the bytecode
 * verifier. #123 produced exactly that: an advice whose code ByteBuddy could not find left an empty
 * {@code suppress} handler range ({@code from 0 to 0}) in every advised method, and the program's
 * first {@code StructuredTaskScope.open} threw {@code ClassFormatError: Illegal exception table
 * range}.
 *
 * <p>The rules are HotSpot's: {@code 0 < code_length < 65536}; for each exception table entry
 * {@code start_pc < end_pc <= code_length} and {@code handler_pc < code_length}. The walk reads the
 * raw bytes, with no class loading and no class-file library, so it sees the table as the JVM will,
 * not as a parser that normalises it. ({@code java.lang.classfile.ClassFile.verify} passes the #123
 * class, and resolves types by loading classes, which gives a {@code ClassCircularityError} inside
 * a transformation.) A class file the walk cannot read to the end is reported as malformed.
 *
 * <p>It is not the JVM's whole format check, and it is not the bytecode verifier: a class it passes
 * can still be refused for another reason.
 */
final class ClassFileCheck {

  private static final int MAGIC = 0xCAFEBABE;
  private static final byte[] CODE = "Code".getBytes(StandardCharsets.UTF_8);
  private static final int MAX_NAME = 200;

  private ClassFileCheck() {}

  /**
   * What the JVM would refuse {@code classFile} for, as HotSpot words it, followed by the method;
   * {@code null} when this check finds nothing. Never throws.
   */
  static String problem(byte[] classFile) {
    try {
      return walk(ByteBuffer.wrap(classFile));
    } catch (RuntimeException e) {
      // BufferUnderflowException, IllegalArgumentException from position(), a bad index
      return "Truncated or malformed class file";
    }
  }

  private static String walk(ByteBuffer in) {
    if (in.getInt() != MAGIC) return "Incompatible magic value";
    in.getShort(); // minor
    in.getShort(); // major
    int count = u2(in);
    var utf8 = new byte[count][];
    for (int i = 1; i < count; i++) {
      int tag = u1(in);
      switch (tag) {
        case 1 -> {
          var bytes = new byte[u2(in)];
          in.get(bytes);
          utf8[i] = bytes;
        }
        case 3, 4 -> skip(in, 4); // Integer, Float
        case 5, 6 -> { // Long, Double take two slots
          skip(in, 8);
          i++;
        }
        case 7, 8, 16, 19, 20 -> skip(in, 2); // Class, String, MethodType, Module, Package
        case 9, 10, 11, 12, 17, 18 -> skip(in, 4); // refs, NameAndType, Dynamic, InvokeDynamic
        case 15 -> skip(in, 3); // MethodHandle
        default -> {
          return "Unknown constant tag " + tag;
        }
      }
    }
    skip(in, 6); // access_flags, this_class, super_class
    skip(in, 2 * u2(in)); // interfaces
    int fields = u2(in);
    for (int f = 0; f < fields; f++) {
      skip(in, 6);
      skipAttributes(in);
    }
    int methods = u2(in);
    for (int m = 0; m < methods; m++) {
      skip(in, 2); // access_flags
      int name = u2(in);
      int descriptor = u2(in);
      int attributes = u2(in);
      for (int a = 0; a < attributes; a++) {
        int attributeName = u2(in);
        int length = in.getInt();
        if (length < 0) return "Truncated or malformed class file";
        int end = in.position() + length;
        if (Arrays.equals(utf8[attributeName], CODE)) {
          String problem = code(in);
          if (problem != null) return problem + " in method " + method(utf8, name, descriptor);
        }
        in.position(end);
      }
    }
    skipAttributes(in); // the class's own
    return in.hasRemaining() ? "Extra bytes at the end of class file" : null;
  }

  /** The problem with the {@code Code} attribute at the buffer's position, or {@code null}. */
  private static String code(ByteBuffer in) {
    skip(in, 4); // max_stack, max_locals
    long codeLength = in.getInt() & 0xFFFFFFFFL;
    if (codeLength == 0 || codeLength >= 65536) return "Invalid method Code length " + codeLength;
    skip(in, (int) codeLength);
    int entries = u2(in);
    for (int e = 0; e < entries; e++) {
      int start = u2(in);
      int end = u2(in);
      int handler = u2(in);
      skip(in, 2); // catch_type
      if (start >= end || end > codeLength) {
        return "Illegal exception table range (" + start + " to " + end + ")";
      }
      if (handler >= codeLength) return "Illegal exception table handler (" + handler + ")";
    }
    return null;
  }

  private static String method(byte[][] utf8, int name, int descriptor) {
    return AgentLog.escape(text(utf8, name) + text(utf8, descriptor), MAX_NAME);
  }

  private static String text(byte[][] utf8, int index) {
    byte[] bytes = index > 0 && index < utf8.length ? utf8[index] : null;
    // modified UTF-8 differs from UTF-8 only for NUL and supplementary characters, never in a JDK
    // method name or descriptor; a difference would only change the message
    return bytes == null ? "?" : new String(bytes, StandardCharsets.UTF_8);
  }

  private static void skipAttributes(ByteBuffer in) {
    int attributes = u2(in);
    for (int a = 0; a < attributes; a++) {
      skip(in, 2);
      int length = in.getInt();
      if (length < 0) throw new IllegalArgumentException("attribute length");
      skip(in, length);
    }
  }

  private static void skip(ByteBuffer in, int bytes) {
    in.position(in.position() + bytes);
  }

  private static int u1(ByteBuffer in) {
    return in.get() & 0xFF;
  }

  private static int u2(ByteBuffer in) {
    return in.getShort() & 0xFFFF;
  }
}
