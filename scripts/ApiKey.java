// SPDX-License-Identifier: Apache-2.0
// The key of a class folder as the compiler sees it on a class path: the classes without their
// method bodies, and every other file whole. javac reads a class path class's members, flags,
// signatures, constants, annotations and nest and permitted classes, never the code of its
// methods; so a compilation against the folder gives the same classes and the same diagnostics
// while this key is the same. Parameter names (local variable table entries at the method start)
// stay in the key, should the classes ever carry them.
// Usage: java scripts/ApiKey.java <folder>: prints the key (hex).

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.LocalVariableInfo;
import java.lang.classfile.attribute.LocalVariableTableAttribute;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

public final class ApiKey {
    private ApiKey() {}

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
            files = walk.filter(Files::isRegularFile)
                    .map(root::relativize)
                    .sorted((a, b) -> a.toString().compareTo(b.toString()))
                    .toList();
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (Path file : files) {
            byte[] bytes = Files.readAllBytes(root.resolve(file));
            byte[] content = file.toString().endsWith(".class") ? withoutCode(bytes) : bytes;
            digest.update(file.toString().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(Long.toString(content.length).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(content);
        }
        System.out.println(HexFormat.of().formatHex(digest.digest(), 0, 16));
    }

    /** The class with its methods' code dropped (in a new constant pool), then the parameter names. */
    private static byte[] withoutCode(byte[] bytes) throws IOException {
        ClassFile classFile = ClassFile.of(ClassFile.ConstantPoolSharingOption.NEW_POOL);
        ClassModel model = classFile.parse(bytes);
        byte[] stripped = classFile.transformClass(model, ClassTransform.transformingMethods((method, element) -> {
            if (!(element instanceof CodeModel)) {
                method.with(element);
            }
        }));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream data = new DataOutputStream(out);
        data.write(stripped);
        for (MethodModel method : model.methods()) {
            CodeModel code = method.code().orElse(null);
            if (code == null) {
                continue;
            }
            for (LocalVariableTableAttribute table : code.findAttributes(Attributes.localVariableTable())) {
                for (LocalVariableInfo local : table.localVariables()) {
                    if (local.startPc() == 0) {
                        data.writeUTF(method.methodName().stringValue()
                                + method.methodType().stringValue());
                        data.writeShort(local.slot());
                        data.writeUTF(local.name().stringValue());
                        data.writeUTF(local.type().stringValue());
                    }
                }
            }
        }
        data.flush();
        return out.toByteArray();
    }
}
