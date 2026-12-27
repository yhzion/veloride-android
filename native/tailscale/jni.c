// JNI side of node.go for inc.fun.joyride.TailnetNative.
#include <jni.h>
#include <stdlib.h>
#include "_cgo_export.h"

static jstring take(JNIEnv *env, char *s) {
	jstring out = s ? (*env)->NewStringUTF(env, s) : NULL;
	free(s);
	return out;
}

JNIEXPORT jstring JNICALL Java_inc_fun_joyride_TailnetNative_start(JNIEnv *env, jobject self, jstring dir, jstring hostname) {
	const char *d = (*env)->GetStringUTFChars(env, dir, NULL);
	const char *h = d ? (*env)->GetStringUTFChars(env, hostname, NULL) : NULL;
	char *failure = h ? tailnet_start((char *)d, (char *)h) : NULL;
	if (h) (*env)->ReleaseStringUTFChars(env, hostname, h);
	if (d) (*env)->ReleaseStringUTFChars(env, dir, d);
	return take(env, failure);
}

JNIEXPORT jbyteArray JNICALL Java_inc_fun_joyride_TailnetNative_http(JNIEnv *env, jobject self, jstring url, jstring key, jbyteArray body, jint timeout) {
	const char *u = (*env)->GetStringUTFChars(env, url, NULL);
	const char *k = u ? (*env)->GetStringUTFChars(env, key, NULL) : NULL;
	jbyte *b = k && body ? (*env)->GetByteArrayElements(env, body, NULL) : NULL;
	jbyteArray out = NULL;
	if (k && (b || !body)) {
		int size = 0;
		void *answer = tailnet_http((char *)u, (char *)k, b, body ? (*env)->GetArrayLength(env, body) : 0, timeout, &size);
		out = (*env)->NewByteArray(env, size);
		if (out) (*env)->SetByteArrayRegion(env, out, 0, size, answer);
		free(answer);
	}
	if (b) (*env)->ReleaseByteArrayElements(env, body, b, JNI_ABORT);
	if (k) (*env)->ReleaseStringUTFChars(env, key, k);
	if (u) (*env)->ReleaseStringUTFChars(env, url, u);
	return out;
}

JNIEXPORT void JNICALL Java_inc_fun_joyride_TailnetNative_stop(JNIEnv *env, jobject self) { tailnet_stop(); }

JNIEXPORT jstring JNICALL Java_inc_fun_joyride_TailnetNative_status(JNIEnv *env, jobject self) { return take(env, tailnet_status()); }

JNIEXPORT jstring JNICALL Java_inc_fun_joyride_TailnetNative_logout(JNIEnv *env, jobject self) { return take(env, tailnet_logout()); }
