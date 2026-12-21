// C interface of ios/pairing (Rust): LinDeck's on-device pairing file (iOS 27 and later).
#include <stddef.h>
#include <stdint.h>

typedef struct LpHost LpHost;
LpHost *lp_host_new(const char *name, const char *model, uint16_t *out_port, char **out_txt_json, char **out_identifier);
int lp_host_accept(LpHost *host, void (*pin_callback)(const char *pin, void *context), void *pin_context,
                   uint8_t **out_data, size_t *out_len, char **out_error);
void lp_host_cancel(const LpHost *host);
void lp_host_free(LpHost *host);
void lp_string_free(char *s);
void lp_bytes_free(uint8_t *data, size_t len);
