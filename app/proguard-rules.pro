# 오류 기록에 남는 스택에서 줄 번호를 알아볼 수 있게 한다.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# 쓰지 않는 선택 기능이 참조하는 클래스들
-dontwarn org.slf4j.impl.**
-dontwarn org.brotli.dec.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.objectweb.asm.**
