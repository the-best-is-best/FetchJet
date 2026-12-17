#include <windows.h>
#include <msi.h>
#include <msiquery.h>
#include <strsafe.h>

extern "C" IMAGE_DOS_HEADER __ImageBase;

static const wchar_t* names(int mask) {
    static const wchar_t* labels[]={L"None",L"Desktop",L"Start menu",L"Desktop and Start menu"};
    return labels[mask & 3];
}

static int selected(HWND window) {
    return (IsDlgButtonChecked(window,102)==BST_CHECKED ? 1 : 0) |
           (IsDlgButtonChecked(window,103)==BST_CHECKED ? 2 : 0);
}

static void review(HWND window) {
    int before=static_cast<int>(GetWindowLongPtr(window,DWLP_USER));
    int after=selected(window);
    wchar_t text[200];
    StringCchPrintf(text,200,L"Keep        FetchJet%s%s\r\nInstall      %s\r\nRemove   %s",
        before & after ? L", " : L"",before & after ? names(before & after) : L"",
        names(after & ~before),names(before & ~after));
    SetDlgItemText(window,104,text);
    EnableWindow(GetDlgItem(window,105),before!=after);
    EnableWindow(GetDlgItem(window,106),before==after);
    SendMessage(window,DM_SETDEFID,before==after ? 106 : 105,0);
}

static INT_PTR CALLBACK dialog(HWND window,UINT message,WPARAM w,LPARAM l) {
    if (message==WM_INITDIALOG) {
        int before=static_cast<int>(l);
        SetWindowLongPtr(window,DWLP_USER,l);
        wchar_t text[100];
        StringCchPrintf(text,100,L"Installed     FetchJet%s%s",before ? L", " : L"",before ? names(before) : L"");
        SetDlgItemText(window,101,text);
        CheckDlgButton(window,102,before & 1 ? BST_CHECKED : BST_UNCHECKED);
        CheckDlgButton(window,103,before & 2 ? BST_CHECKED : BST_UNCHECKED);
        review(window);
        SetForegroundWindow(window);
        return TRUE;
    }
    if (message!=WM_COMMAND) return FALSE;
    switch (LOWORD(w)) {
        case 102: case 103: review(window); break;
        case 105: case 106: EndDialog(window,10+selected(window)); break;
        case IDCANCEL: EndDialog(window,0); break;
        default: return FALSE;
    }
    return TRUE;
}

extern "C" __declspec(dllexport) UINT __stdcall Review(MSIHANDLE session) {
    wchar_t product[40]={};
    DWORD size=40;
    if (MsiGetProperty(session,L"ProductCode",product,&size)!=ERROR_SUCCESS) return ERROR_INSTALL_FAILURE;
    INSTALLSTATE desktop=INSTALLSTATE_UNKNOWN,menu=INSTALLSTATE_UNKNOWN;
    if (MsiQueryComponentState(product,nullptr,MSIINSTALLCONTEXT_USERUNMANAGED,
        L"{4B0F2E61-8C3A-4D57-9E1B-2A6C7D8E9F01}",&desktop)!=ERROR_SUCCESS ||
        MsiQueryComponentState(product,nullptr,MSIINSTALLCONTEXT_USERUNMANAGED,
        L"{5C1A3F72-9D4B-4E68-8F2C-3B7D8E9FA012}",&menu)!=ERROR_SUCCESS)
        return ERROR_INSTALL_FAILURE;
    int mask=(desktop==INSTALLSTATE_LOCAL ? 1 : 0) | (menu==INSTALLSTATE_LOCAL ? 2 : 0);
    wchar_t level[16]={};
    DWORD length=16;
    if (MsiGetProperty(session,L"FJ_DISPLAY",level,&length)!=ERROR_SUCCESS) return ERROR_INSTALL_FAILURE;
    if (lstrcmp(level,L"4")==0) {
        INT_PTR result=DialogBoxParam(reinterpret_cast<HINSTANCE>(&__ImageBase),MAKEINTRESOURCE(100),
            nullptr,dialog,mask);
        if (result==0) return ERROR_INSTALL_USEREXIT;
        if (result<10 || result>13) return ERROR_INSTALL_FAILURE;
        mask=static_cast<int>(result-10);
    }
    if (MsiSetProperty(session,L"JP_INSTALL_DESKTOP_SHORTCUT",mask & 1 ? L"1" : L"0")!=ERROR_SUCCESS)
        return ERROR_INSTALL_FAILURE;
    return MsiSetProperty(session,L"JP_INSTALL_STARTMENU_SHORTCUT",mask & 2 ? L"1" : L"0");
}
