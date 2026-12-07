# Перекодирование картинок для зрителей (Viewer.kt, ViewerImages) работает там, где есть javax.imageio (компьютер).
# На Android этих классов нет, вызов ловит сбой и отдаёт картинку как есть, поэтому R8 не должен падать на их отсутствии.
-dontwarn java.awt.**
-dontwarn javax.imageio.**
