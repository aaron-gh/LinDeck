//! lindeck-pairing-file UDID OUTPUT: writes the pairing file for the iPhone UDID (connected over USB)
//! to OUTPUT: this Mac's lockdown pairing record with the UDID, plus a new Remote Pairing record
//! (public_key, private_key, identifier, alt_irk), as iloader makes it. Also turns on Wi-Fi debugging
//! (com.apple.mobile.wireless_lockdown EnableWifiDebugging).

use idevice::lockdown::LockdownClient;
use idevice::remote_pairing::{RemotePairingLockdownService, RpPairingFile};
use idevice::usbmuxd::{UsbmuxdAddr, UsbmuxdConnection};
use idevice::IdeviceService;

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<String> = std::env::args().collect();
    if args.len() != 3 {
        eprintln!("Usage: lindeck-pairing-file UDID OUTPUT");
        std::process::exit(2);
    }
    let (udid, output) = (&args[1], &args[2]);

    let mut usbmuxd = UsbmuxdConnection::default().await?;
    let device = usbmuxd
        .get_devices()
        .await?
        .into_iter()
        .find(|d| d.udid == *udid)
        .ok_or("the iPhone is not connected")?;
    let provider = device.to_provider(UsbmuxdAddr::from_env_var()?, "lindeck-pairing-file");

    let mut pairing = usbmuxd.get_pair_record(udid).await?;
    pairing.udid = Some(udid.clone());

    let mut lockdown = LockdownClient::connect(&provider).await?;
    lockdown.start_session(&pairing).await?;
    lockdown
        .set_value("EnableWifiDebugging", true.into(), Some("com.apple.mobile.wireless_lockdown"))
        .await?;

    let service = RemotePairingLockdownService::connect(&provider).await?;
    let host = "lindeck-mac";
    let mut client = service.into_client(host).map_err(|_| "no Remote Pairing socket")?;
    let mut rp = RpPairingFile::generate(host);
    client.connect(&mut rp, async || "000000".to_string()).await?;

    let lockdown_plist: plist::Value = plist::from_bytes(&pairing.serialize()?)?;
    let rp_plist: plist::Value = plist::from_bytes(&rp.to_bytes())?;
    let mut merged = lockdown_plist.into_dictionary().ok_or("lockdown record is not a dictionary")?;
    for (k, v) in rp_plist.into_dictionary().ok_or("Remote Pairing record is not a dictionary")? {
        merged.insert(k, v);
    }
    plist::Value::Dictionary(merged).to_file_xml(output)?;
    println!("Pairing file written: {output}");
    Ok(())
}
