#include "../bench.c"
#include <stdio.h>
int main(void) {
    for (int i=0; i<6; ++i) printf("%.3f ms\n", Java_com_ce2apk_Boot_next32Millis(NULL,NULL));
}
