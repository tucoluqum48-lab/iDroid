#include <stdio.h>
#include "../../installer/adhoc_sign.h"
int main(int argc, char **argv) {
  if (argc < 3) return 2;
  int r = adhoc_resign_file(argv[1], argv[2], NULL);
  printf("resign %s: %d\n", argv[1], r);
  return r < 0 ? 1 : 0;
}
